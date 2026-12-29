package com.ds.torrent.peer;

import com.ds.torrent.common.JsonCodec;
import com.ds.torrent.common.MapUtil;
import com.ds.torrent.common.TorrentMeta;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thread-safe piece storage, SHA-256 verification, bitfield encoding, and
 * atomic .bitfield.json crash-recovery / resume manager.
 *
 * Windows-safe: never keeps RandomAccessFile handles open across method calls
 * so finalizing (.part -> final file) never fails with sharing violations.
 */
public final class PieceManager {

    public enum BlockResult {
        PARTIAL,
        VERIFIED,
        CORRUPT,
        IGNORED
    }

    private final TorrentMeta meta;
    private final Path downloadDir;
    private final Path finalPath;
    private final Path partPath;
    private final Path statePath;

    private final Object lock = new Object();
    private final boolean[] have;
    private final Map<Integer, Map<Integer, byte[]>> partialBuffers = new HashMap<>();

    private int completedCount = 0;
    private boolean finalized = false;
    private long bytesDownloaded = 0;
    private long bytesUploaded = 0;
    private int badPiecesRejected = 0;
    private int verifiedPiecesCount = 0;

    public PieceManager(TorrentMeta meta, Path downloadDir, Path seedSourceFile) throws IOException {
        this.meta = meta;
        this.downloadDir = downloadDir;
        Files.createDirectories(downloadDir);
        this.finalPath = downloadDir.resolve(meta.getFileName());
        this.partPath = downloadDir.resolve(meta.getFileName() + ".part");
        this.statePath = downloadDir.resolve(meta.getFileName() + ".bitfield.json");
        this.have = new boolean[meta.getNumPieces()];

        if (seedSourceFile != null) {
            initFromSeedFile(seedSourceFile);
        } else {
            loadResumeState();
        }
    }

    private void initFromSeedFile(Path sourceFile) throws IOException {
        synchronized (lock) {
            if (!Files.isRegularFile(sourceFile)) {
                throw new IOException("Seed source file does not exist: " + sourceFile);
            }
            Path srcAbs = sourceFile.toAbsolutePath().normalize();
            Path dstAbs = finalPath.toAbsolutePath().normalize();
            if (!srcAbs.equals(dstAbs)) {
                Files.copy(srcAbs, dstAbs, StandardCopyOption.REPLACE_EXISTING);
            }
            for (int i = 0; i < have.length; i++) {
                have[i] = true;
            }
            completedCount = have.length;
            finalized = true;
            saveStateLocked();
        }
    }

    private void loadResumeState() throws IOException {
        synchronized (lock) {
            // Case 1: Already fully downloaded and SHA-256 matches
            if (Files.isRegularFile(finalPath) && Files.size(finalPath) == meta.getFileSize()) {
                String expected = meta.getFileSha256();
                if (expected.isEmpty() || TorrentMeta.computeFileSha256(finalPath).equalsIgnoreCase(expected)) {
                    for (int i = 0; i < have.length; i++) {
                        have[i] = true;
                    }
                    completedCount = have.length;
                    finalized = true;
                    saveStateLocked();
                    return;
                }
            }

            // Case 2: Resume from .part + .bitfield.json with full SHA-256 verification of claimed pieces
            if (Files.isRegularFile(partPath) && Files.isRegularFile(statePath)) {
                try {
                    String raw = Files.readString(statePath, StandardCharsets.UTF_8);
                    Map<String, Object> state = JsonCodec.parseObject(raw);
                    String ih = MapUtil.str(state, "info_hash", "");
                    if (ih.equalsIgnoreCase(meta.getInfoHashHex())) {
                        Object rawHave = state.get("have_pieces");
                        if (rawHave instanceof List<?> list) {
                            try (RandomAccessFile raf = new RandomAccessFile(partPath.toFile(), "r")) {
                                for (Object item : list) {
                                    int idx = (item instanceof Number n) ? n.intValue() : Integer.parseInt(String.valueOf(item));
                                    if (idx < 0 || idx >= have.length || have[idx]) continue;
                                    int pSize = meta.pieceSize(idx);
                                    long offset = (long) idx * meta.getPieceLength();
                                    if (offset + pSize > raf.length()) continue;
                                    byte[] buf = new byte[pSize];
                                    raf.seek(offset);
                                    raf.readFully(buf);
                                    String digest = TorrentMeta.sha256Hex(buf);
                                    if (digest.equalsIgnoreCase(meta.getPieceHashes().get(idx))) {
                                        have[idx] = true;
                                        completedCount++;
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Corrupted state file; fall back cleanly to fresh download
                }
            }

            ensurePartFileLocked();
            if (completedCount == have.length && have.length > 0) {
                finalizeCompleteFileLocked();
            } else {
                saveStateLocked();
            }
        }
    }

    private void ensurePartFileLocked() throws IOException {
        if (!Files.exists(partPath) || Files.size(partPath) != meta.getFileSize()) {
            try (RandomAccessFile raf = new RandomAccessFile(partPath.toFile(), "rw")) {
                raf.setLength(meta.getFileSize());
            }
        }
    }

    /**
     * Pre-loads only a subset of pieces from a source file into .part (for split-seeder
     * demos and zero-seeder P2P swarm tests).
     */
    public void seedPartialSubset(Path sourceFile, Collection<Integer> pieceIndices) throws IOException {
        synchronized (lock) {
            ensurePartFileLocked();
            try (RandomAccessFile src = new RandomAccessFile(sourceFile.toFile(), "r");
                 RandomAccessFile dst = new RandomAccessFile(partPath.toFile(), "rw")) {
                for (int idx : pieceIndices) {
                    if (idx < 0 || idx >= have.length) continue;
                    int pSize = meta.pieceSize(idx);
                    long offset = (long) idx * meta.getPieceLength();
                    byte[] buf = new byte[pSize];
                    src.seek(offset);
                    src.readFully(buf);
                    dst.seek(offset);
                    dst.write(buf);
                    if (!have[idx]) {
                        have[idx] = true;
                        completedCount++;
                    }
                }
            }
            if (completedCount == have.length && have.length > 0) {
                finalizeCompleteFileLocked();
            } else {
                saveStateLocked();
            }
        }
    }

    public BlockResult addBlock(int pieceIndex, int begin, byte[] data) throws IOException {
        synchronized (lock) {
            if (pieceIndex < 0 || pieceIndex >= have.length) {
                return BlockResult.IGNORED;
            }
            if (have[pieceIndex]) {
                return BlockResult.IGNORED;
            }
            int pSize = meta.pieceSize(pieceIndex);
            if (begin < 0 || data == null || data.length == 0 || begin + data.length > pSize) {
                return BlockResult.IGNORED;
            }

            Map<Integer, byte[]> blocks = partialBuffers.computeIfAbsent(pieceIndex, k -> new HashMap<>());
            blocks.put(begin, data);
            bytesDownloaded += data.length;

            List<TorrentMeta.BlockSpec> expected = meta.blocksForPiece(pieceIndex);
            for (TorrentMeta.BlockSpec spec : expected) {
                byte[] b = blocks.get(spec.begin());
                if (b == null || b.length != spec.length()) {
                    return BlockResult.PARTIAL;
                }
            }

            // Assemble complete piece and verify SHA-256
            byte[] full = new byte[pSize];
            for (TorrentMeta.BlockSpec spec : expected) {
                byte[] b = blocks.get(spec.begin());
                System.arraycopy(b, 0, full, spec.begin(), spec.length());
            }
            partialBuffers.remove(pieceIndex);

            String actualHash = TorrentMeta.sha256Hex(full);
            String expectedHash = meta.getPieceHashes().get(pieceIndex);
            if (!actualHash.equalsIgnoreCase(expectedHash)) {
                badPiecesRejected++;
                return BlockResult.CORRUPT;
            }

            ensurePartFileLocked();
            long offset = (long) pieceIndex * meta.getPieceLength();
            try (RandomAccessFile raf = new RandomAccessFile(partPath.toFile(), "rw")) {
                raf.seek(offset);
                raf.write(full);
            }

            have[pieceIndex] = true;
            completedCount++;
            verifiedPiecesCount++;

            if (completedCount == have.length) {
                finalizeCompleteFileLocked();
            } else {
                saveStateLocked();
            }
            return BlockResult.VERIFIED;
        }
    }

    public byte[] readBlock(int pieceIndex, int begin, int length) throws IOException {
        synchronized (lock) {
            if (pieceIndex < 0 || pieceIndex >= have.length || !have[pieceIndex]) {
                return null;
            }
            int pSize = meta.pieceSize(pieceIndex);
            if (begin < 0 || length <= 0 || begin + length > pSize) {
                return null;
            }
            Path src = (finalized && Files.isRegularFile(finalPath)) ? finalPath : partPath;
            if (!Files.isRegularFile(src)) {
                return null;
            }
            byte[] buf = new byte[length];
            long offset = (long) pieceIndex * meta.getPieceLength() + begin;
            try (RandomAccessFile raf = new RandomAccessFile(src.toFile(), "r")) {
                raf.seek(offset);
                raf.readFully(buf);
            }
            bytesUploaded += length;
            return buf;
        }
    }

    public void discardPieceBuffer(int pieceIndex) {
        synchronized (lock) {
            partialBuffers.remove(pieceIndex);
        }
    }

    public boolean hasPartialBlock(int pieceIndex, int begin) {
        synchronized (lock) {
            Map<Integer, byte[]> m = partialBuffers.get(pieceIndex);
            return m != null && m.containsKey(begin);
        }
    }

    public Set<Integer> getPartialPieceIndices() {
        synchronized (lock) {
            return new HashSet<>(partialBuffers.keySet());
        }
    }

    private void finalizeCompleteFileLocked() throws IOException {
        if (finalized) {
            return;
        }
        if (Files.isRegularFile(partPath)) {
            Files.move(partPath, finalPath, StandardCopyOption.REPLACE_EXISTING);
        }
        finalized = true;
        saveStateLocked();
    }

    private void saveStateLocked() {
        List<Integer> haveList = new ArrayList<>(completedCount);
        for (int i = 0; i < have.length; i++) {
            if (have[i]) haveList.add(i);
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("info_hash", meta.getInfoHashHex());
        doc.put("file_name", meta.getFileName());
        doc.put("num_pieces", have.length);
        doc.put("completed", completedCount);
        doc.put("have_pieces", haveList);

        Path tmp = statePath.resolveSibling(statePath.getFileName().toString() + ".tmp");
        try {
            Files.writeString(tmp, JsonCodec.stringify(doc), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicEx) {
                Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    public byte[] encodeBitfield() {
        synchronized (lock) {
            int nBytes = (have.length + 7) / 8;
            byte[] out = new byte[nBytes];
            for (int i = 0; i < have.length; i++) {
                if (have[i]) {
                    out[i / 8] |= (byte) (1 << (7 - (i % 8)));
                }
            }
            return out;
        }
    }

    public static Set<Integer> decodeBitfield(byte[] raw, int numPieces) {
        Set<Integer> result = new HashSet<>();
        if (raw == null) return result;
        for (int i = 0; i < numPieces; i++) {
            int byteIdx = i / 8;
            if (byteIdx >= raw.length) break;
            if ((raw[byteIdx] & (1 << (7 - (i % 8)))) != 0) {
                result.add(i);
            }
        }
        return result;
    }

    public boolean hasPiece(int index) {
        synchronized (lock) {
            return index >= 0 && index < have.length && have[index];
        }
    }

    public boolean hasAnyPiece() {
        synchronized (lock) {
            return completedCount > 0;
        }
    }

    public boolean isComplete() {
        synchronized (lock) {
            return completedCount == have.length && have.length > 0;
        }
    }

    public int getCompletedCount() {
        synchronized (lock) {
            return completedCount;
        }
    }

    public int getNumPieces() {
        return have.length;
    }

    public long getBytesLeft() {
        synchronized (lock) {
            long left = 0;
            for (int i = 0; i < have.length; i++) {
                if (!have[i]) left += meta.pieceSize(i);
            }
            return left;
        }
    }

    public long getBytesDownloaded() {
        synchronized (lock) { return bytesDownloaded; }
    }

    public long getBytesUploaded() {
        synchronized (lock) { return bytesUploaded; }
    }

    public int getBadPiecesRejected() {
        synchronized (lock) { return badPiecesRejected; }
    }

    public int getVerifiedPiecesCount() {
        synchronized (lock) { return verifiedPiecesCount; }
    }

    public Path getFinalPath() {
        return finalPath;
    }

    public Path getPartPath() {
        return partPath;
    }

    public Path getStatePath() {
        return statePath;
    }

    /**
     * Returns an array of length numPieces for UI grid rendering:
     * 0 = missing, 1 = downloading/in-progress, 2 = SHA-256 verified.
     */
    public int[] pieceStates(Set<Integer> inflightPieces) {
        synchronized (lock) {
            int[] states = new int[have.length];
            for (int i = 0; i < have.length; i++) {
                if (have[i]) {
                    states[i] = 2;
                } else if (partialBuffers.containsKey(i)
                        || (inflightPieces != null && inflightPieces.contains(i))) {
                    states[i] = 1;
                } else {
                    states[i] = 0;
                }
            }
            return states;
        }
    }

    public boolean verifyFinalSha256() throws IOException {
        synchronized (lock) {
            if (!Files.isRegularFile(finalPath)) return false;
            String expected = meta.getFileSha256();
            if (expected.isEmpty()) return true;
            return TorrentMeta.computeFileSha256(finalPath).equalsIgnoreCase(expected);
        }
    }
}
