package com.ds.torrent.peer;

import com.ds.torrent.common.TorrentMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Rarest-First Piece Scheduler with In-Progress Priority, Endgame Mode,
 * block timeout expiry, and tainted-piece tracking for bad-peer purges.
 */
public final class PieceScheduler {

    public record BlockKey(int pieceIndex, int begin, int length) {
    }

    private final TorrentMeta meta;
    private final long blockTimeoutMs;
    private final Map<String, Set<Integer>> peerAvailability = new HashMap<>();
    private final Map<BlockKey, Map<String, Long>> inflight = new HashMap<>();
    private final Map<Integer, Set<String>> pieceContributors = new HashMap<>();
    private final Random rng = new Random();

    public PieceScheduler(TorrentMeta meta, double blockTimeoutSec) {
        this.meta = meta;
        this.blockTimeoutMs = Math.max(500L, (long) (blockTimeoutSec * 1000.0));
    }

    public PieceScheduler(TorrentMeta meta) {
        this(meta, 4.0);
    }

    public synchronized void updatePeerBitfield(String peerKey, Set<Integer> pieces) {
        peerAvailability.put(peerKey, new HashSet<>(pieces));
    }

    public synchronized void addPeerHave(String peerKey, int pieceIndex) {
        peerAvailability.computeIfAbsent(peerKey, k -> new HashSet<>()).add(pieceIndex);
    }

    public synchronized void removePeer(String peerKey) {
        peerAvailability.remove(peerKey);
        Iterator<Map.Entry<BlockKey, Map<String, Long>>> it = inflight.entrySet().iterator();
        while (it.hasNext()) {
            Map<String, Long> peersMap = it.next().getValue();
            peersMap.remove(peerKey);
            if (peersMap.isEmpty()) {
                it.remove();
            }
        }
    }

    public synchronized boolean isInterestedIn(String peerKey, PieceManager pm) {
        Set<Integer> peerHas = peerAvailability.get(peerKey);
        if (peerHas == null || peerHas.isEmpty()) return false;
        for (int idx : peerHas) {
            if (!pm.hasPiece(idx)) return true;
        }
        return false;
    }

    public synchronized boolean isEndgame(PieceManager pm) {
        int total = meta.getNumPieces();
        int remaining = total - pm.getCompletedCount();
        if (remaining <= 0) return false;
        int threshold = Math.max(2, (int) Math.ceil(total * 0.05));
        return remaining <= threshold;
    }

    public synchronized List<BlockKey> nextBlocksForPeer(String peerKey, PieceManager pm, int maxCount) {
        List<BlockKey> result = new ArrayList<>();
        if (maxCount <= 0 || pm.isComplete()) return result;

        long now = System.currentTimeMillis();
        expireTimeoutsLocked(now);

        Set<Integer> peerHas = peerAvailability.get(peerKey);
        if (peerHas == null || peerHas.isEmpty()) return result;

        // Compute global rarity across all known peers
        Map<Integer, Integer> rarity = new HashMap<>();
        for (Set<Integer> avail : peerAvailability.values()) {
            for (int p : avail) {
                rarity.merge(p, 1, Integer::sum);
            }
        }

        Set<Integer> inProgress = pm.getPartialPieceIndices();
        for (BlockKey bk : inflight.keySet()) {
            inProgress.add(bk.pieceIndex());
        }

        // Split missing candidate pieces that this peer owns into in-progress vs fresh
        List<Integer> priorityInProgress = new ArrayList<>();
        List<Integer> freshPieces = new ArrayList<>();
        for (int idx : peerHas) {
            if (pm.hasPiece(idx)) continue;
            if (inProgress.contains(idx)) {
                priorityInProgress.add(idx);
            } else {
                freshPieces.add(idx);
            }
        }

        // Random tie-breaking map so peers spread across equal-rarity pieces
        Map<Integer, Integer> tieBreak = new HashMap<>();
        for (int idx : priorityInProgress) tieBreak.put(idx, rng.nextInt());
        for (int idx : freshPieces) tieBreak.put(idx, rng.nextInt());

        Comparator<Integer> rarestFirst = Comparator
                .comparingInt((Integer p) -> rarity.getOrDefault(p, Integer.MAX_VALUE))
                .thenComparingInt(p -> tieBreak.getOrDefault(p, 0));

        priorityInProgress.sort(rarestFirst);
        freshPieces.sort(rarestFirst);

        List<Integer> ordered = new ArrayList<>(priorityInProgress.size() + freshPieces.size());
        ordered.addAll(priorityInProgress);
        ordered.addAll(freshPieces);

        boolean endgame = isEndgame(pm);

        for (int pieceIdx : ordered) {
            if (result.size() >= maxCount) break;
            for (TorrentMeta.BlockSpec spec : meta.blocksForPiece(pieceIdx)) {
                if (result.size() >= maxCount) break;
                if (pm.hasPartialBlock(pieceIdx, spec.begin())) continue;

                BlockKey bk = new BlockKey(pieceIdx, spec.begin(), spec.length());
                Map<String, Long> holders = inflight.get(bk);
                if (!endgame) {
                    if (holders != null && !holders.isEmpty()) continue;
                } else {
                    if (holders != null && holders.containsKey(peerKey)) continue;
                }

                inflight.computeIfAbsent(bk, k -> new HashMap<>()).put(peerKey, now);
                result.add(bk);
            }
        }
        return result;
    }

    /**
     * Marks a block received from fromPeerKey.
     * Returns any OTHER peerKeys that also had this block in-flight (for Endgame CANCEL).
     */
    public synchronized Set<String> markBlockReceived(int pieceIndex, int begin, int length, String fromPeerKey) {
        pieceContributors.computeIfAbsent(pieceIndex, k -> new HashSet<>()).add(fromPeerKey);
        BlockKey bk = new BlockKey(pieceIndex, begin, length);
        Map<String, Long> holders = inflight.remove(bk);
        Set<String> cancelTargets = new HashSet<>();
        if (holders != null) {
            for (String p : holders.keySet()) {
                if (!p.equals(fromPeerKey)) {
                    cancelTargets.add(p);
                }
            }
        }
        return cancelTargets;
    }

    public synchronized void markPieceComplete(int pieceIndex) {
        clearPieceLocked(pieceIndex);
    }

    public synchronized void resetPiece(int pieceIndex) {
        clearPieceLocked(pieceIndex);
    }

    /**
     * When a peer is banned for sending corrupt data, immediately purge any
     * incomplete pieces that received partial blocks from that peer so honest
     * peers are never falsely blamed when completing the poisoned piece.
     */
    public synchronized List<Integer> purgeIncompleteFromPeer(String badPeerKey, PieceManager pm) {
        List<Integer> purged = new ArrayList<>();
        for (Map.Entry<Integer, Set<String>> e : new ArrayList<>(pieceContributors.entrySet())) {
            int pieceIdx = e.getKey();
            if (!pm.hasPiece(pieceIdx) && e.getValue().contains(badPeerKey)) {
                pm.discardPieceBuffer(pieceIdx);
                clearPieceLocked(pieceIdx);
                purged.add(pieceIdx);
            }
        }
        return purged;
    }

    public synchronized Set<Integer> getInflightPieceIndices() {
        Set<Integer> out = new HashSet<>();
        for (BlockKey bk : inflight.keySet()) {
            out.add(bk.pieceIndex());
        }
        return out;
    }

    private void clearPieceLocked(int pieceIndex) {
        pieceContributors.remove(pieceIndex);
        inflight.keySet().removeIf(bk -> bk.pieceIndex() == pieceIndex);
    }

    private void expireTimeoutsLocked(long now) {
        Iterator<Map.Entry<BlockKey, Map<String, Long>>> it = inflight.entrySet().iterator();
        while (it.hasNext()) {
            Map<String, Long> holders = it.next().getValue();
            holders.entrySet().removeIf(e -> (now - e.getValue()) > blockTimeoutMs);
            if (holders.isEmpty()) {
                it.remove();
            }
        }
    }
}
