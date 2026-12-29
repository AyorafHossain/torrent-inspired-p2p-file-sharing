package com.ds.torrent.peer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * BitTorrent Tit-for-Tat Choking Algorithm:
 *  - Regular slots (default 3): unchoke the top 3 fastest reciprocating peers
 *  - Optimistic slot (1): randomly rotate 1 additional peer every 10 seconds
 *    to bootstrap brand-new leechers and discover faster peers.
 */
public final class ChokeManager {

    private final int regularSlots;
    private final long optimisticIntervalMs;
    private final Map<String, Long> bytesFromPeer = new HashMap<>();
    private final Random rng = new Random();

    private String optimisticPeer = null;
    private long lastOptimisticMs = 0L;

    public ChokeManager(int regularSlots, long optimisticIntervalMs) {
        this.regularSlots = Math.max(1, regularSlots);
        this.optimisticIntervalMs = Math.max(1_000L, optimisticIntervalMs);
    }

    public ChokeManager() {
        this(3, 10_000L);
    }

    public synchronized void recordBytesFromPeer(String peerKey, int numBytes) {
        if (peerKey == null || numBytes <= 0) return;
        bytesFromPeer.merge(peerKey, (long) numBytes, Long::sum);
    }

    public synchronized void removePeer(String peerKey) {
        bytesFromPeer.remove(peerKey);
        if (peerKey != null && peerKey.equals(optimisticPeer)) {
            optimisticPeer = null;
        }
    }

    public synchronized Set<String> evaluate(Set<String> interestedPeers, boolean isSeeder) {
        Set<String> unchoked = new HashSet<>();
        if (interestedPeers == null || interestedPeers.isEmpty()) {
            optimisticPeer = null;
            return unchoked;
        }

        List<String> candidates = new ArrayList<>(interestedPeers);
        Map<String, Integer> tieBreak = new HashMap<>();
        for (String p : candidates) tieBreak.put(p, rng.nextInt());

        candidates.sort((a, b) -> {
            if (!isSeeder) {
                long ra = bytesFromPeer.getOrDefault(a, 0L);
                long rb = bytesFromPeer.getOrDefault(b, 0L);
                int cmp = Long.compare(rb, ra);
                if (cmp != 0) return cmp;
            }
            return Integer.compare(tieBreak.get(a), tieBreak.get(b));
        });

        for (int i = 0; i < Math.min(regularSlots, candidates.size()); i++) {
            unchoked.add(candidates.get(i));
        }

        // Remaining choked interested peers are eligible for optimistic unchoke
        List<String> chokedPool = new ArrayList<>();
        for (String p : candidates) {
            if (!unchoked.contains(p)) chokedPool.add(p);
        }

        long now = System.currentTimeMillis();
        if (optimisticPeer == null
                || !chokedPool.contains(optimisticPeer)
                || (now - lastOptimisticMs) >= optimisticIntervalMs) {
            if (!chokedPool.isEmpty()) {
                optimisticPeer = chokedPool.get(rng.nextInt(chokedPool.size()));
                lastOptimisticMs = now;
            } else {
                optimisticPeer = null;
            }
        }
        if (optimisticPeer != null) {
            unchoked.add(optimisticPeer);
        }

        // Decay counters smoothly (EWMA-like) for next choke evaluation window
        for (Map.Entry<String, Long> e : bytesFromPeer.entrySet()) {
            e.setValue(e.getValue() / 2L);
        }
        return unchoked;
    }

    public synchronized String getOptimisticPeer() {
        return optimisticPeer;
    }
}
