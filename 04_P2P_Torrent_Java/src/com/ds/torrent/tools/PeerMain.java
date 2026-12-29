package com.ds.torrent.tools;

import com.ds.torrent.common.TorrentMeta;
import com.ds.torrent.peer.PeerNode;
import com.ds.torrent.tracker.TrackerServer;

import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Standalone CLI Peer Node (Seeder or Leecher) for headless multi-machine runs
 * and cross-language Java <-> Python interoperability testing.
 */
public final class PeerMain {

    public static void main(String[] args) throws Exception {
        Path torrentPath = null;
        Path downloadDir = Path.of("downloads");
        Path seedFile = null;
        int port = 6881;
        String peerId = null;
        String ip = null;
        boolean exitOnComplete = false;
        int timeoutSec = 120;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--torrent" -> { if (i + 1 < args.length) torrentPath = Path.of(args[++i]); }
                case "--download-dir" -> { if (i + 1 < args.length) downloadDir = Path.of(args[++i]); }
                case "--seed-file" -> { if (i + 1 < args.length) seedFile = Path.of(args[++i]); }
                case "--port" -> { if (i + 1 < args.length) port = Integer.parseInt(args[++i]); }
                case "--peer-id" -> { if (i + 1 < args.length) peerId = args[++i]; }
                case "--ip" -> { if (i + 1 < args.length) ip = args[++i]; }
                case "--exit-on-complete" -> exitOnComplete = true;
                case "--timeout-sec" -> { if (i + 1 < args.length) timeoutSec = Integer.parseInt(args[++i]); }
                default -> { }
            }
        }

        if (torrentPath == null) {
            System.err.println("Usage: PeerMain --torrent <file.p2ptorrent> --port <port> --download-dir <dir> [--seed-file <file>] [--peer-id <id>] [--ip <ip>] [--exit-on-complete]");
            System.exit(2);
        }

        if (ip == null || ip.isBlank()) {
            ip = TrackerServer.detectLanIp();
        }
        if (peerId == null || peerId.isBlank()) {
            peerId = String.format("JavaPeer-%04x", ThreadLocalRandom.current().nextInt(0x1000, 0xFFFF));
        }

        TorrentMeta meta = TorrentMeta.load(torrentPath);
        PeerNode node = new PeerNode(meta, peerId, port, downloadDir, seedFile, ip);
        node.setEventListener((tag, msg) -> System.out.println("[" + tag + "] " + msg));

        Runtime.getRuntime().addShutdownHook(new Thread(node::stop, "peer-cli-shutdown"));
        node.start();

        if (exitOnComplete) {
            boolean ok = node.awaitCompletion(timeoutSec * 1000L);
            if (!ok) {
                System.err.println("[ERROR] Timed out waiting for completion after " + timeoutSec + "s");
                node.stop();
                System.exit(1);
            }
            boolean hashOk = node.getPieceManager().verifyFinalSha256();
            node.stop();
            if (!hashOk) {
                System.err.println("[ERROR] Final SHA-256 verification failed!");
                System.exit(1);
            }
            System.out.println("[OK] Verified 100% SHA-256 match: " + node.getPieceManager().getFinalPath().toAbsolutePath());
            System.exit(0);
        } else {
            Thread.currentThread().join();
        }
    }
}
