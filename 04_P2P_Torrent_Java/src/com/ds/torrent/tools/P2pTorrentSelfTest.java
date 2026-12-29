package com.ds.torrent.tools;

import com.ds.torrent.common.JsonCodec;
import com.ds.torrent.common.MapUtil;
import com.ds.torrent.common.TorrentMeta;
import com.ds.torrent.common.WireProtocol;
import com.ds.torrent.peer.PeerNode;
import com.ds.torrent.tracker.TrackerServer;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Comprehensive Automated Verification Suite (J-00 through J-07) for Java P2P Torrent.
 *
 *  J-00: Non-aligned file chunking (550,123 B), .p2ptorrent round-trip, NUL-padded trailing-zero peer IDs
 *  J-01: Split-seeder multi-peer swarm (Seeder-10 even + Seeder-20 odd -> Leecher-1 & Leecher-2)
 *  J-02: 100% corrupt peer fault injection -> 3-strike ban + tainted partial-piece purge + honest recovery
 *  J-03: Crash/interrupt & .bitfield.json resume with disk corruption detection & recovery
 *  J-04: Zero-full-seeder pure P2P swarm (3 disjoint 1/3rd peers -> all 3 complete 100% SHA-256)
 *  J-05: Wrong info_hash handshake rejection (security & swarm isolation)
 *  J-06: Tracker /announce, /scrape, /swarms HTML & JSON, HTTP 400 validation, TTL peer reaping
 *  J-07: Tiny 480-byte 1-piece file edge case (file_size < block_length)
 */
public final class P2pTorrentSelfTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("================================================================");
        System.out.println("  Java 17 P2P Torrent — Automated Self-Test Suite (J-00 .. J-07)");
        System.out.println("================================================================");

        Path tmpRoot = Files.createTempDirectory("java_p2p_torrent_test_");
        try {
            run("J-00 Non-aligned Chunking, Metainfo & Wire Handshake", () -> testJ00ChunkingAndWire(tmpRoot.resolve("j00")));
            run("J-01 Split-Seeder Multi-Peer Concurrent Download (Seeder-10/20)", () -> testJ01SplitSeeders(tmpRoot.resolve("j01")));
            run("J-02 Corrupt Peer 3-Strike Ban, Tainted Purge & Clean Recovery", () -> testJ02CorruptPeerBan(tmpRoot.resolve("j02")));
            run("J-03 Interrupt & .bitfield.json Resume + Corrupt Disk Re-Verify", () -> testJ03InterruptResume(tmpRoot.resolve("j03")));
            run("J-04 Zero-Full-Seeder Pure P2P Swarm (3 Disjoint 1/3rd Peers)", () -> testJ04ZeroSeederSwarm(tmpRoot.resolve("j04")));
            run("J-05 Wrong info_hash Handshake Rejection", () -> testJ05WrongInfoHash(tmpRoot.resolve("j05")));
            run("J-06 Tracker /announce, /scrape, /swarms, HTTP 400 & TTL Reaper", P2pTorrentSelfTest::testJ06TrackerEndpointsAndTtl);
            run("J-07 Tiny 480-Byte 1-Piece File Edge Case", () -> testJ07TinyOnePieceFile(tmpRoot.resolve("j07")));
        } finally {
            deleteTree(tmpRoot);
        }

        System.out.println("================================================================");
        System.out.printf("  RESULT: %d PASSED, %d FAILED%n", passed, failed);
        System.out.println("================================================================");
        if (failed > 0) {
            System.exit(1);
        }
    }

    @FunctionalInterface
    private interface TestBody {
        void execute() throws Exception;
    }

    private static void run(String name, TestBody body) {
        long t0 = System.currentTimeMillis();
        try {
            body.execute();
            long dt = System.currentTimeMillis() - t0;
            System.out.printf("  [PASS] %-62s (%d ms)%n", name, dt);
            passed++;
        } catch (Throwable ex) {
            long dt = System.currentTimeMillis() - t0;
            System.out.printf("  [FAIL] %-62s (%d ms)%n", name, dt);
            ex.printStackTrace(System.out);
            failed++;
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static Path createPayload(Path file, int sizeBytes, long seed) throws IOException {
        Files.createDirectories(file.getParent());
        byte[] data = new byte[sizeBytes];
        new Random(seed).nextBytes(data);
        Files.write(file, data);
        return file;
    }

    private static void testJ00ChunkingAndWire(Path dir) throws Exception {
        Path src = createPayload(dir.resolve("sample_550k.bin"), 550_123, 1001L);
        Path torrentFile = dir.resolve("sample_550k.bin.p2ptorrent");
        TorrentMeta created = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:17800/announce", 65_536, 16_384, torrentFile);

        check(created.getNumPieces() == 9, "Expected 9 pieces for 550,123 bytes, got " + created.getNumPieces());
        check(created.pieceSize(0) == 65_536, "Expected full 65536B piece 0");
        check(created.pieceSize(8) == 25_835, "Expected trailing piece size 25835B, got " + created.pieceSize(8));
        check(created.blocksForPiece(8).size() == 2, "Expected 2 blocks for last piece");

        TorrentMeta loaded = TorrentMeta.load(torrentFile);
        check(created.getInfoHashHex().equals(loaded.getInfoHashHex()), "info_hash mismatch after save/load");
        check(created.getFileSha256().equals(loaded.getFileSha256()), "file_sha256 mismatch after save/load");

        // Verify NUL-padded handshake preserves trailing '0' in peer_id ("Seeder-10")
        WireProtocol.Handshake hs = new WireProtocol.Handshake(loaded.getInfoHashBytes(), "Seeder-10");
        byte[] encoded = hs.encode();
        check(encoded.length == 72, "Handshake must be 72 bytes");
        WireProtocol.Handshake decoded = WireProtocol.Handshake.decode(encoded);
        check("Seeder-10".equals(decoded.peerId()), "Trailing '0' corrupted in peerId: '" + decoded.peerId() + "'");
        check(Arrays.equals(loaded.getInfoHashBytes(), decoded.infoHash()), "Handshake infoHash round-trip mismatch");
    }

    private static void testJ01SplitSeeders(Path dir) throws Exception {
        int trkPort = 17810;
        Path src = createPayload(dir.resolve("split_payload.bin"), 550_123, 2002L);
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:" + trkPort + "/announce", 65_536, 16_384, dir.resolve("split.p2ptorrent"));

        TrackerServer tracker = new TrackerServer(trkPort, 30_000L, 1);
        tracker.start();
        List<PeerNode> nodes = new ArrayList<>();
        try {
            List<Integer> even = new ArrayList<>();
            List<Integer> odd = new ArrayList<>();
            for (int i = 0; i < meta.getNumPieces(); i++) {
                if (i % 2 == 0) even.add(i); else odd.add(i);
            }

            PeerNode s10 = new PeerNode(meta, "Seeder-10", 17811, dir.resolve("s10"), null, "127.0.0.1");
            s10.getPieceManager().seedPartialSubset(src, even);
            PeerNode s20 = new PeerNode(meta, "Seeder-20", 17812, dir.resolve("s20"), null, "127.0.0.1");
            s20.getPieceManager().seedPartialSubset(src, odd);
            PeerNode l1 = new PeerNode(meta, "Leecher-1", 17813, dir.resolve("l1"), null, "127.0.0.1");
            PeerNode l2 = new PeerNode(meta, "Leecher-2", 17814, dir.resolve("l2"), null, "127.0.0.1");

            nodes.addAll(List.of(s10, s20, l1, l2));
            for (PeerNode n : nodes) n.start();

            for (PeerNode n : nodes) {
                check(n.awaitCompletion(25_000L), n.getPeerId() + " did not complete within 25s");
                check(n.getPieceManager().verifyFinalSha256(), n.getPeerId() + " SHA-256 verification failed");
            }
        } finally {
            for (PeerNode n : nodes) n.stop();
            tracker.stop();
        }
    }

    private static void testJ02CorruptPeerBan(Path dir) throws Exception {
        int trkPort = 17820;
        Path src = createPayload(dir.resolve("corrupt_test.bin"), 393_216, 3003L); // 6 pieces
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:" + trkPort + "/announce", 65_536, 16_384, dir.resolve("corrupt.p2ptorrent"));

        TrackerServer tracker = new TrackerServer(trkPort, 30_000L, 1);
        tracker.start();
        PeerNode honest = null, malicious = null, leecher = null;
        try {
            malicious = new PeerNode(meta, "Bad-Seeder", 17821, dir.resolve("bad"), src, "127.0.0.1");
            malicious.setCorruptPieceChance(1.0); // 100% corrupt blocks!
            honest = new PeerNode(meta, "Good-Seeder", 17822, dir.resolve("good"), src, "127.0.0.1");
            leecher = new PeerNode(meta, "Verify-Leecher", 17823, dir.resolve("leech"), null, "127.0.0.1");

            // Start malicious first so leecher is guaranteed to encounter corrupt blocks & trigger 3-strike ban
            malicious.start();
            leecher.start();

            long deadline = System.currentTimeMillis() + 10_000L;
            while (!leecher.getBannedPeers().contains("Bad-Seeder") && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
            check(leecher.getBannedPeers().contains("Bad-Seeder"),
                    "Leecher should have banned Bad-Seeder after 3 corrupt pieces (rejected="
                            + leecher.getPieceManager().getBadPiecesRejected() + ")");
            check(leecher.getPieceManager().getBadPiecesRejected() >= 3,
                    "Expected >= 3 corrupt pieces rejected");

            // Now bring honest seeder online and ensure clean 100% recovery (including purged tainted pieces)
            honest.start();
            check(leecher.awaitCompletion(20_000L), "Verify-Leecher did not recover cleanly from Good-Seeder");
            check(leecher.getPieceManager().verifyFinalSha256(), "Final SHA-256 mismatch after recovery");
        } finally {
            if (leecher != null) leecher.stop();
            if (honest != null) honest.stop();
            if (malicious != null) malicious.stop();
            tracker.stop();
        }
    }

    private static void testJ03InterruptResume(Path dir) throws Exception {
        int trkPort = 17830;
        Path src = createPayload(dir.resolve("resume_payload.bin"), 524_288, 4004L); // 8 pieces
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:" + trkPort + "/announce", 65_536, 16_384, dir.resolve("resume.p2ptorrent"));

        // Step 1: Simulate an interrupted download that finished pieces 0..3
        Path dlDir = dir.resolve("leecher_resume");
        PeerNode initial = new PeerNode(meta, "Resume-Peer", 17832, dlDir, null, "127.0.0.1");
        initial.getPieceManager().seedPartialSubset(src, List.of(0, 1, 2, 3));
        check(initial.getPieceManager().getCompletedCount() == 4, "Pre-seed expected 4 pieces");
        check(Files.isRegularFile(initial.getPieceManager().getStatePath()), ".bitfield.json must exist");

        // Deliberately tamper with piece #2 on disk to prove resume re-hashes claimed pieces!
        try (RandomAccessFile raf = new RandomAccessFile(initial.getPieceManager().getPartPath().toFile(), "rw")) {
            raf.seek(2L * 65_536L + 100);
            int b = raf.read();
            raf.seek(2L * 65_536L + 100);
            raf.write(b ^ 0xFF);
        }

        // Step 2: Re-open PeerNode from same directory — must detect only 3 valid pieces (0, 1, 3)
        PeerNode resumed = new PeerNode(meta, "Resume-Peer", 17832, dlDir, null, "127.0.0.1");
        check(resumed.getPieceManager().getCompletedCount() == 3,
                "Expected 3 valid pieces after disk tamper detection, got " + resumed.getPieceManager().getCompletedCount());
        check(!resumed.getPieceManager().hasPiece(2), "Tampered piece #2 must be invalidated on resume");

        TrackerServer tracker = new TrackerServer(trkPort, 30_000L, 1);
        tracker.start();
        PeerNode seeder = new PeerNode(meta, "Resume-Seeder", 17831, dir.resolve("seeder"), src, "127.0.0.1");
        try {
            seeder.start();
            resumed.start();
            check(resumed.awaitCompletion(20_000L), "Resumed peer did not complete within 20s");
            check(resumed.getPieceManager().verifyFinalSha256(), "Resumed file SHA-256 verification failed");
        } finally {
            resumed.stop();
            seeder.stop();
            tracker.stop();
        }
    }

    private static void testJ04ZeroSeederSwarm(Path dir) throws Exception {
        int trkPort = 17840;
        Path src = createPayload(dir.resolve("zero_seeder.bin"), 589_824, 5005L); // 9 pieces
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:" + trkPort + "/announce", 65_536, 16_384, dir.resolve("zero.p2ptorrent"));

        TrackerServer tracker = new TrackerServer(trkPort, 30_000L, 1);
        tracker.start();
        List<PeerNode> peers = new ArrayList<>();
        try {
            PeerNode p1 = new PeerNode(meta, "Swarm-P1", 17841, dir.resolve("p1"), null, "127.0.0.1");
            p1.getPieceManager().seedPartialSubset(src, List.of(0, 1, 2));
            PeerNode p2 = new PeerNode(meta, "Swarm-P2", 17842, dir.resolve("p2"), null, "127.0.0.1");
            p2.getPieceManager().seedPartialSubset(src, List.of(3, 4, 5));
            PeerNode p3 = new PeerNode(meta, "Swarm-P3", 17843, dir.resolve("p3"), null, "127.0.0.1");
            p3.getPieceManager().seedPartialSubset(src, List.of(6, 7, 8));

            peers.addAll(List.of(p1, p2, p3));
            for (PeerNode p : peers) {
                check(!p.getPieceManager().isComplete(), "No peer should start at 100%");
                p.start();
            }
            for (PeerNode p : peers) {
                check(p.awaitCompletion(25_000L), p.getPeerId() + " did not complete in zero-seeder swarm");
                check(p.getPieceManager().verifyFinalSha256(), p.getPeerId() + " SHA-256 mismatch");
            }
        } finally {
            for (PeerNode p : peers) p.stop();
            tracker.stop();
        }
    }

    private static void testJ05WrongInfoHash(Path dir) throws Exception {
        Path src = createPayload(dir.resolve("auth.bin"), 65_536, 6006L);
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "", 65_536, 16_384, dir.resolve("auth.p2ptorrent"));

        PeerNode seeder = new PeerNode(meta, "Guard-Seeder", 17851, dir.resolve("s"), src, "127.0.0.1");
        seeder.start();
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress("127.0.0.1", 17851), 2000);
            sock.setSoTimeout(2000);
            DataOutputStream out = new DataOutputStream(sock.getOutputStream());
            DataInputStream in = new DataInputStream(sock.getInputStream());

            byte[] wrongHash = new byte[32];
            Arrays.fill(wrongHash, (byte) 0xAB);
            WireProtocol.writeHandshake(out, new WireProtocol.Handshake(wrongHash, "Intruder-Peer"));

            int nextByte = in.read();
            check(nextByte == -1, "Expected remote peer to close socket on wrong info_hash, instead read byte " + nextByte);
        } finally {
            seeder.stop();
        }
    }

    private static void testJ06TrackerEndpointsAndTtl() throws Exception {
        int trkPort = 17860;
        TrackerServer tracker = new TrackerServer(trkPort, 800L, 1);
        tracker.start();
        try {
            String fakeHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

            // 1. Valid announce
            HttpResp r1 = httpGet("http://127.0.0.1:" + trkPort + "/announce?info_hash=" + fakeHash
                    + "&peer_id=Peer-Alpha&ip=127.0.0.1&port=19001&left=0&event=started");
            check(r1.code == 200, "Announce expected 200, got " + r1.code);

            // 2. Invalid numeric query param must return HTTP 400 (not 500)
            HttpResp rBad = httpGet("http://127.0.0.1:" + trkPort + "/announce?info_hash=" + fakeHash
                    + "&peer_id=Peer-Bad&port=19002&left=notanumber");
            check(rBad.code == 400, "Expected HTTP 400 for invalid left param, got " + rBad.code);

            // 3. /scrape JSON
            HttpResp rScrape = httpGet("http://127.0.0.1:" + trkPort + "/scrape?info_hash=" + fakeHash);
            check(rScrape.code == 200, "Scrape expected 200");
            Map<String, Object> sc = JsonCodec.parseObject(rScrape.body);
            check(MapUtil.lng(sc, "complete", -1) == 1L, "Scrape should report 1 seeder");

            // 4. /swarms HTML + /swarms?format=json
            HttpResp rHtml = httpGet("http://127.0.0.1:" + trkPort + "/swarms");
            check(rHtml.code == 200 && rHtml.body.contains("Peer-Alpha"), "/swarms HTML missing Peer-Alpha");
            HttpResp rJson = httpGet("http://127.0.0.1:" + trkPort + "/swarms?format=json");
            check(rJson.code == 200 && MapUtil.lng(JsonCodec.parseObject(rJson.body), "swarm_count", 0) == 1L,
                    "/swarms?format=json expected swarm_count=1");

            // 5. Wait past 800ms TTL and verify stale peer is reaped
            Thread.sleep(1150L);
            HttpResp rAfter = httpGet("http://127.0.0.1:" + trkPort + "/scrape?info_hash=" + fakeHash);
            Map<String, Object> scAfter = JsonCodec.parseObject(rAfter.body);
            check(MapUtil.lng(scAfter, "peers", -1) == 0L,
                    "Expected TTL reaper to remove stale peer, got " + scAfter.get("peers"));
        } finally {
            tracker.stop();
        }
    }

    private static void testJ07TinyOnePieceFile(Path dir) throws Exception {
        int trkPort = 17870;
        Path src = createPayload(dir.resolve("tiny_480b.txt"), 480, 7007L);
        TorrentMeta meta = TorrentMeta.createAndSave(
                src, "http://127.0.0.1:" + trkPort + "/announce", 65_536, 16_384, dir.resolve("tiny.p2ptorrent"));
        check(meta.getNumPieces() == 1 && meta.pieceSize(0) == 480, "Tiny file should have 1 piece of 480 bytes");

        TrackerServer tracker = new TrackerServer(trkPort, 30_000L, 1);
        tracker.start();
        PeerNode seeder = new PeerNode(meta, "Tiny-Seeder", 17871, dir.resolve("s"), null, "127.0.0.1");
        seeder.getPieceManager().seedPartialSubset(src, List.of(0));
        PeerNode leecher = new PeerNode(meta, "Tiny-Leecher", 17872, dir.resolve("l"), null, "127.0.0.1");
        try {
            check(seeder.getPieceManager().isComplete(), "seedPartialSubset on 1-piece file must finalize");
            seeder.start();
            leecher.start();
            check(seeder.awaitCompletion(2000L), "Already-complete seeder awaitCompletion must return immediately");
            check(leecher.awaitCompletion(15_000L), "Tiny-Leecher did not finish within 15s");
            check(leecher.getPieceManager().verifyFinalSha256(), "Tiny file SHA-256 verification failed");
        } finally {
            leecher.stop();
            seeder.stop();
            tracker.stop();
        }
    }

    private record HttpResp(int code, String body) {}

    private static HttpResp httpGet(String urlStr) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(2000);
        c.setReadTimeout(2000);
        int code = c.getResponseCode();
        byte[] bytes = (code >= 400 ? c.getErrorStream() : c.getInputStream()).readAllBytes();
        c.disconnect();
        return new HttpResp(code, new String(bytes, StandardCharsets.UTF_8));
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }
}
