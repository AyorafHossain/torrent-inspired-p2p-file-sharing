package com.ds.torrent.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * BitTorrent-style .p2ptorrent metainfo generator and loader.
 * Uses the exact same canonical SHA-256 info_hash and JSON schema as the Python
 * P2P Torrent project so Java and Python peers interoperate seamlessly!
 */
public final class TorrentMeta {

    public static final int DEFAULT_PIECE_LENGTH = 65_536; // 64 KB
    public static final int DEFAULT_BLOCK_LENGTH = 16_384; // 16 KB

    public record BlockSpec(int begin, int length) {
    }

    private final String announce;
    private final String fileName;
    private final long fileSize;
    private final int pieceLength;
    private final int blockLength;
    private final List<String> pieceHashes;
    private final String infoHashHex;
    private final byte[] infoHashBytes;
    private final String fileSha256;
    private final String createdAt;

    public TorrentMeta(
            String announce,
            String fileName,
            long fileSize,
            int pieceLength,
            int blockLength,
            List<String> pieceHashes,
            String infoHashHex,
            String fileSha256,
            String createdAt) {
        this.announce = announce;
        this.fileName = fileName;
        this.fileSize = fileSize;
        this.pieceLength = pieceLength;
        this.blockLength = blockLength;
        this.pieceHashes = Collections.unmodifiableList(new ArrayList<>(pieceHashes));
        this.infoHashHex = infoHashHex.toLowerCase(Locale.ROOT);
        this.infoHashBytes = hexToBytes(this.infoHashHex);
        this.fileSha256 = fileSha256 == null ? "" : fileSha256.toLowerCase(Locale.ROOT);
        this.createdAt = createdAt == null ? "" : createdAt;
    }

    public String getAnnounce() { return announce; }
    public String getFileName() { return fileName; }
    public long getFileSize() { return fileSize; }
    public int getPieceLength() { return pieceLength; }
    public int getBlockLength() { return blockLength; }
    public List<String> getPieceHashes() { return pieceHashes; }
    public int getNumPieces() { return pieceHashes.size(); }
    public String getInfoHashHex() { return infoHashHex; }
    public byte[] getInfoHashBytes() { return infoHashBytes.clone(); }
    public String getFileSha256() { return fileSha256; }
    public String getCreatedAt() { return createdAt; }

    public int pieceSize(int pieceIndex) {
        if (pieceIndex < 0 || pieceIndex >= pieceHashes.size()) {
            throw new IndexOutOfBoundsException("Piece index out of range: " + pieceIndex);
        }
        if (pieceIndex == pieceHashes.size() - 1) {
            long rem = fileSize % pieceLength;
            return rem == 0 ? pieceLength : (int) rem;
        }
        return pieceLength;
    }

    public List<BlockSpec> blocksForPiece(int pieceIndex) {
        int pSize = pieceSize(pieceIndex);
        List<BlockSpec> blocks = new ArrayList<>();
        int offset = 0;
        while (offset < pSize) {
            int len = Math.min(blockLength, pSize - offset);
            blocks.add(new BlockSpec(offset, len));
            offset += len;
        }
        return blocks;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("file_name", fileName);
        info.put("file_size", fileSize);
        info.put("piece_length", pieceLength);
        info.put("block_length", blockLength);
        info.put("piece_hashes", pieceHashes);
        info.put("file_sha256", fileSha256);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("announce", announce);
        root.put("created_at", createdAt.isEmpty() ? Instant.now().toString() : createdAt);
        root.put("info", info);
        return root;
    }

    public Path save(Path target) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, JsonCodec.stringifyPretty(toMap()), StandardCharsets.UTF_8);
        return target;
    }

    @SuppressWarnings("unchecked")
    public static TorrentMeta load(Path file) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        Map<String, Object> root = JsonCodec.parseObject(raw);
        Map<String, Object> info = MapUtil.map(root, "info");
        if (info == null) {
            throw new IOException("Invalid .p2ptorrent file: missing info dictionary");
        }
        List<String> hashes = new ArrayList<>();
        Object rawHashes = info.get("piece_hashes");
        if (rawHashes instanceof List<?> list) {
            for (Object h : list) {
                hashes.add(String.valueOf(h).toLowerCase(Locale.ROOT));
            }
        }
        String infoHash = computeInfoHash(info);
        return new TorrentMeta(
                MapUtil.str(root, "announce", "http://127.0.0.1:6880/announce"),
                MapUtil.str(info, "file_name", "download.bin"),
                MapUtil.lng(info, "file_size", 0L),
                (int) MapUtil.lng(info, "piece_length", DEFAULT_PIECE_LENGTH),
                (int) MapUtil.lng(info, "block_length", DEFAULT_BLOCK_LENGTH),
                hashes,
                infoHash,
                MapUtil.str(info, "file_sha256", ""),
                MapUtil.str(root, "created_at", ""));
    }

    public static TorrentMeta createAndSave(
            Path sourceFile, String announceUrl, int pieceLength, int blockLength, Path outputPath) throws IOException {
        if (!Files.isRegularFile(sourceFile)) {
            throw new IOException("Source file not found: " + sourceFile);
        }
        long fileSize = Files.size(sourceFile);
        if (fileSize <= 0) {
            throw new IOException("Cannot create torrent from an empty file.");
        }
        if (blockLength <= 0 || pieceLength < blockLength) {
            throw new IllegalArgumentException("pieceLength must be >= blockLength > 0");
        }

        List<String> pieceHashes = new ArrayList<>();
        MessageDigest fullDigest = sha256();
        byte[] buf = new byte[pieceLength];

        try (InputStream in = Files.newInputStream(sourceFile)) {
            while (true) {
                int readTotal = 0;
                while (readTotal < pieceLength) {
                    int n = in.read(buf, readTotal, pieceLength - readTotal);
                    if (n < 0) break;
                    readTotal += n;
                }
                if (readTotal == 0) break;
                fullDigest.update(buf, 0, readTotal);
                MessageDigest pd = sha256();
                pd.update(buf, 0, readTotal);
                pieceHashes.add(bytesToHex(pd.digest()));
            }
        }

        String fileSha = bytesToHex(fullDigest.digest());
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("file_name", sourceFile.getFileName().toString());
        info.put("file_size", fileSize);
        info.put("piece_length", pieceLength);
        info.put("block_length", blockLength);
        info.put("piece_hashes", pieceHashes);
        info.put("file_sha256", fileSha);

        String infoHash = computeInfoHash(info);
        TorrentMeta meta = new TorrentMeta(
                announceUrl,
                sourceFile.getFileName().toString(),
                fileSize,
                pieceLength,
                blockLength,
                pieceHashes,
                infoHash,
                fileSha,
                Instant.now().toString());

        Path out = outputPath != null
                ? outputPath
                : sourceFile.resolveSibling(sourceFile.getFileName().toString() + ".p2ptorrent");
        meta.save(out);
        return meta;
    }

    /**
     * Canonical SHA-256 over sorted-key compact JSON of info dict — byte-identical
     * to Python's json.dumps(info, sort_keys=True, separators=(",", ":")).
     */
    public static String computeInfoHash(Map<String, Object> info) {
        Object sorted = canonicalize(info);
        String compact = JsonCodec.stringify(sorted);
        return sha256Hex(compact.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Object canonicalize(Object val) {
        if (val instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sorted.put(String.valueOf(e.getKey()), canonicalize(e.getValue()));
            }
            return sorted;
        }
        if (val instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(canonicalize(item));
            }
            return out;
        }
        return val;
    }

    public static String computeFileSha256(Path file) throws IOException {
        MessageDigest md = sha256();
        byte[] buf = new byte[131_072];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) md.update(buf, 0, n);
            }
        }
        return bytesToHex(md.digest());
    }

    public static String sha256Hex(byte[] data) {
        return bytesToHex(sha256().digest(data));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public static byte[] hexToBytes(String hex) {
        if (hex == null || hex.length() % 2 != 0) {
            throw new IllegalArgumentException("Invalid hex string");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("Invalid hex char");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
