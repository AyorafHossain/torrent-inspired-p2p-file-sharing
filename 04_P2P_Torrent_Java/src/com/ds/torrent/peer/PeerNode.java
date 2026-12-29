package com.ds.torrent.peer;

import com.ds.torrent.common.JsonCodec;
import com.ds.torrent.common.MapUtil;
import com.ds.torrent.common.TorrentMeta;
import com.ds.torrent.common.WireProtocol;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Full-featured BitTorrent-style P2P Peer Node (Simultaneous Seeder + Leecher).
 *
 * Features:
 *  - TCP ServerSocket acceptor + outbound peer dialer
 *  - Deterministic lexicographical dual-connect tie-breaker (zero deadlocks)
 *  - HTTP Tracker /announce client with started / periodic / completed / stopped events
 *  - Rarest-First piece scheduling + Endgame Mode + CANCEL messages
 *  - Tit-for-Tat choking (3 regular + 1 optimistic unchoke)
 *  - Immediate partial seeding via HAVE broadcast after every verified piece
 *  - Per-piece SHA-256 verification + 3-strike bad-peer ban + tainted partial-piece purge
 *  - Optional fault-injection (corruptPieceChance) & visual pace (demoDelayMs)
 */
public final class PeerNode {

    private static final int PIPELINE_DEPTH = 6;

    public record Telemetry(
            String peerId,
            int port,
            String role,
            int completedPieces,
            int totalPieces,
            double percent,
            double downKbps,
            double upKbps,
            int connectedPeers,
            int badPiecesRejected,
            int bannedCount,
            long bytesDownloaded,
            long bytesUploaded,
            int[] pieceStates,
            boolean complete,
            boolean endgame) {
    }

    private final TorrentMeta meta;
    private final String peerId;
    private final int listenPort;
    private final String advertiseIp;
    private final PieceManager pieceManager;
    private final PieceScheduler scheduler;
    private final ChokeManager chokeManager;

    private volatile double corruptPieceChance = 0.0;
    private volatile int demoDelayMs = 0;
    private volatile int maxBadStrikes = 3;
    private volatile BiConsumer<String, String> eventListener;

    private final Object peersLock = new Object();
    private final Map<String, PeerConnection> peers = new ConcurrentHashMap<>();
    private final Set<String> dialingTargets = ConcurrentHashMap.newKeySet();
    private final Set<String> bannedPeers = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> badStrikes = new ConcurrentHashMap<>();
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();

    private final CountDownLatch completionLatch = new CountDownLatch(1);
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private ExecutorService ioExecutor;
    private ScheduledExecutorService ticker;
    private Thread acceptThread;
    private Thread announceThread;

    // Rate measurement state
    private long lastRateSampleMs = System.currentTimeMillis();
    private long lastDownBytes = 0;
    private long lastUpBytes = 0;
    private volatile double smoothedDownKbps = 0.0;
    private volatile double smoothedUpKbps = 0.0;
    private volatile int trackerIntervalSec = 3;
    private volatile boolean sentCompletedEvent = false;

    public PeerNode(
            TorrentMeta meta,
            String peerId,
            int listenPort,
            Path downloadDir,
            Path seedSourceFile,
            String advertiseIp) throws IOException {
        this.meta = meta;
        this.peerId = peerId;
        this.listenPort = listenPort;
        this.advertiseIp = (advertiseIp == null || advertiseIp.isBlank()) ? "127.0.0.1" : advertiseIp.trim();
        this.pieceManager = new PieceManager(meta, downloadDir, seedSourceFile);
        this.scheduler = new PieceScheduler(meta, 3.5);
        this.chokeManager = new ChokeManager(3, 10_000L);
    }

    public PieceManager getPieceManager() { return pieceManager; }
    public TorrentMeta getMeta() { return meta; }
    public String getPeerId() { return peerId; }
    public int getListenPort() { return listenPort; }
    public boolean isRunning() { return running; }

    public void setCorruptPieceChance(double chance) {
        this.corruptPieceChance = Math.max(0.0, Math.min(1.0, chance));
    }

    public void setDemoDelayMs(int delayMs) {
        this.demoDelayMs = Math.max(0, delayMs);
    }

    public void setMaxBadStrikes(int strikes) {
        this.maxBadStrikes = Math.max(1, strikes);
    }

    public void setEventListener(BiConsumer<String, String> listener) {
        this.eventListener = listener;
    }

    public void start() throws IOException {
        if (running) return;
        running = true;

        if (pieceManager.isComplete()) {
            completionLatch.countDown();
        }

        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("0.0.0.0", listenPort), 64);

        ioExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "peer-io-" + peerId);
            t.setDaemon(true);
            return t;
        });

        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "peer-tick-" + peerId);
            t.setDaemon(true);
            return t;
        });

        acceptThread = new Thread(this::acceptLoop, "peer-accept-" + peerId);
        acceptThread.setDaemon(true);
        acceptThread.start();

        announceThread = new Thread(this::announceLoop, "peer-announce-" + peerId);
        announceThread.setDaemon(true);
        announceThread.start();

        ticker.scheduleAtFixedRate(this::pumpAllRequests, 150, 300, TimeUnit.MILLISECONDS);
        ticker.scheduleAtFixedRate(this::evaluateChokes, 800, 2000, TimeUnit.MILLISECONDS);
        ticker.scheduleAtFixedRate(this::sampleRates, 500, 500, TimeUnit.MILLISECONDS);

        emit("INFO", peerId + " listening on :" + listenPort
                + " (" + pieceManager.getCompletedCount() + "/" + meta.getNumPieces() + " pieces)");
    }

    public void stop() {
        if (!running) return;
        running = false;

        if (ticker != null) {
            ticker.shutdownNow();
        }
        if (announceThread != null) {
            announceThread.interrupt();
        }
        // Best-effort tracker stopped event (quick timeout so shutdown stays snappy)
        try {
            announceOnce("stopped");
        } catch (Exception ignored) {
        }

        // Close every active socket first so blocked reads exit immediately
        for (Socket s : new ArrayList<>(activeSockets)) {
            try { s.close(); } catch (IOException ignored) {}
        }
        activeSockets.clear();
        for (PeerConnection c : new ArrayList<>(peers.values())) {
            c.close();
        }
        peers.clear();

        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
        if (ioExecutor != null) {
            ioExecutor.shutdownNow();
        }
        if (acceptThread != null) {
            try { acceptThread.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }

    public boolean awaitCompletion(long timeoutMs) throws InterruptedException {
        if (pieceManager.isComplete()) return true;
        return completionLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public Set<String> getBannedPeers() {
        return Collections.unmodifiableSet(new HashSet<>(bannedPeers));
    }

    public int getConnectedPeerCount() {
        return peers.size();
    }

    public Telemetry telemetry() {
        int completed = pieceManager.getCompletedCount();
        int total = meta.getNumPieces();
        double pct = total == 0 ? 100.0 : (completed * 100.0) / total;
        boolean complete = pieceManager.isComplete();
        return new Telemetry(
                peerId,
                listenPort,
                complete ? "SEEDER" : "LEECHER",
                completed,
                total,
                pct,
                smoothedDownKbps,
                smoothedUpKbps,
                peers.size(),
                pieceManager.getBadPiecesRejected(),
                bannedPeers.size(),
                pieceManager.getBytesDownloaded(),
                pieceManager.getBytesUploaded(),
                pieceManager.pieceStates(scheduler.getInflightPieceIndices()),
                complete,
                scheduler.isEndgame(pieceManager));
    }

    private void sampleRates() {
        long now = System.currentTimeMillis();
        long dt = Math.max(1L, now - lastRateSampleMs);
        long curDown = pieceManager.getBytesDownloaded();
        long curUp = pieceManager.getBytesUploaded();
        double instDown = ((curDown - lastDownBytes) / 1024.0) / (dt / 1000.0);
        double instUp = ((curUp - lastUpBytes) / 1024.0) / (dt / 1000.0);
        smoothedDownKbps = 0.5 * smoothedDownKbps + 0.5 * Math.max(0.0, instDown);
        smoothedUpKbps = 0.5 * smoothedUpKbps + 0.5 * Math.max(0.0, instUp);
        if (smoothedDownKbps < 0.05) smoothedDownKbps = 0.0;
        if (smoothedUpKbps < 0.05) smoothedUpKbps = 0.0;
        lastDownBytes = curDown;
        lastUpBytes = curUp;
        lastRateSampleMs = now;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket sock = serverSocket.accept();
                if (!running) {
                    sock.close();
                    break;
                }
                activeSockets.add(sock);
                ioExecutor.submit(() -> handleConnection(sock, false, null, sock.getInetAddress().getHostAddress(), sock.getPort()));
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    public void connectToPeer(String ip, int port, String expectedPeerId) {
        if (!running) return;
        if (expectedPeerId != null) {
            if (expectedPeerId.equals(this.peerId) || bannedPeers.contains(expectedPeerId) || peers.containsKey(expectedPeerId)) {
                return;
            }
        }
        String targetKey = ip + ":" + port;
        if (!dialingTargets.add(targetKey)) return;

        ioExecutor.submit(() -> {
            Socket sock = null;
            try {
                sock = new Socket();
                sock.connect(new InetSocketAddress(ip, port), 2500);
                if (!running) {
                    sock.close();
                    return;
                }
                activeSockets.add(sock);
                handleConnection(sock, true, expectedPeerId, ip, port);
            } catch (IOException ignored) {
                if (sock != null) {
                    activeSockets.remove(sock);
                    try { sock.close(); } catch (IOException ignored2) {}
                }
            } finally {
                dialingTargets.remove(targetKey);
            }
        });
    }

    private void handleConnection(Socket sock, boolean outbound, String expectedPeerId, String remoteIp, int remotePort) {
        PeerConnection conn = null;
        try {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(6000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 32_768));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream(), 32_768));

            WireProtocol.Handshake ours = new WireProtocol.Handshake(meta.getInfoHashBytes(), peerId);
            WireProtocol.Handshake theirs;
            if (outbound) {
                WireProtocol.writeHandshake(out, ours);
                theirs = WireProtocol.readHandshake(in);
            } else {
                theirs = WireProtocol.readHandshake(in);
                if (!Arrays.equals(theirs.infoHash(), meta.getInfoHashBytes())) {
                    emit("INFO", peerId + " rejected wrong info_hash from " + remoteIp + ":" + remotePort);
                    return;
                }
                WireProtocol.writeHandshake(out, ours);
            }

            if (!Arrays.equals(theirs.infoHash(), meta.getInfoHashBytes())) {
                emit("INFO", peerId + " rejected wrong info_hash from " + remoteIp + ":" + remotePort);
                return;
            }

            String remoteId = theirs.peerId();
            if (remoteId.isEmpty() || remoteId.equals(this.peerId) || bannedPeers.contains(remoteId)) {
                return;
            }

            conn = new PeerConnection(remoteId, remoteIp, remotePort, outbound, sock, in, out);

            // Deterministic lexicographical dual-connect tie-breaker
            synchronized (peersLock) {
                PeerConnection existing = peers.get(remoteId);
                if (existing != null && existing.alive) {
                    boolean newWins = (outbound && peerId.compareTo(remoteId) < 0)
                            || (!outbound && remoteId.compareTo(peerId) < 0);
                    if (!newWins) {
                        conn = null;
                        return;
                    }
                    existing.close();
                }
                peers.put(remoteId, conn);
            }

            // Use a moderate read timeout so keep-alive & clean shutdown stay responsive
            sock.setSoTimeout(2500);

            if (pieceManager.hasAnyPiece()) {
                conn.send(WireProtocol.encodeBitfield(pieceManager.encodeBitfield()));
            }

            emit("PEER", peerId + " <-> " + remoteId + " connected");

            while (running && conn.alive) {
                WireProtocol.WireMessage msg;
                try {
                    msg = WireProtocol.readMessage(in);
                } catch (SocketTimeoutException timeout) {
                    // Normal idle timeout; loop checks running flag and keeps alive
                    continue;
                } catch (EOFException eof) {
                    break;
                }
                if (msg == null) {
                    // KEEP_ALIVE
                    continue;
                }
                dispatchMessage(conn, msg);
            }
        } catch (IOException ignored) {
            // Normal disconnect or shutdown
        } finally {
            activeSockets.remove(sock);
            if (conn != null) {
                conn.alive = false;
                synchronized (peersLock) {
                    if (peers.get(conn.remotePeerId) == conn) {
                        peers.remove(conn.remotePeerId);
                        scheduler.removePeer(conn.remotePeerId);
                        chokeManager.removePeer(conn.remotePeerId);
                    }
                }
                conn.close();
            } else {
                try { sock.close(); } catch (IOException ignored) {}
            }
        }
    }

    private void dispatchMessage(PeerConnection conn, WireProtocol.WireMessage msg) throws IOException {
        switch (msg.msgId()) {
            case WireProtocol.MSG_CHOKE -> {
                conn.peerChoking = true;
                conn.clearPending();
            }
            case WireProtocol.MSG_UNCHOKE -> {
                conn.peerChoking = false;
                pumpPeerRequests(conn);
            }
            case WireProtocol.MSG_INTERESTED -> {
                conn.peerInterested = true;
                // Fast-start: immediately unchoke if we have open slots so transfer starts without waiting
                if (conn.amChoking && countUnchoked() < 4) {
                    conn.amChoking = false;
                    conn.send(WireProtocol.encodeSimple(WireProtocol.MSG_UNCHOKE));
                }
            }
            case WireProtocol.MSG_NOT_INTERESTED -> conn.peerInterested = false;
            case WireProtocol.MSG_HAVE -> {
                int idx = WireProtocol.decodeHave(msg.payload());
                if (idx >= 0 && idx < meta.getNumPieces()) {
                    scheduler.addPeerHave(conn.remotePeerId, idx);
                    updateInterest(conn);
                    if (!conn.peerChoking && conn.amInterested) {
                        pumpPeerRequests(conn);
                    }
                }
            }
            case WireProtocol.MSG_BITFIELD -> {
                Set<Integer> remotePieces = PieceManager.decodeBitfield(msg.payload(), meta.getNumPieces());
                scheduler.updatePeerBitfield(conn.remotePeerId, remotePieces);
                updateInterest(conn);
                if (!conn.peerChoking && conn.amInterested) {
                    pumpPeerRequests(conn);
                }
            }
            case WireProtocol.MSG_REQUEST -> {
                if (conn.amChoking) return;
                WireProtocol.BlockRequest req = WireProtocol.decodeRequestOrCancel(msg.payload());
                byte[] block = pieceManager.readBlock(req.index(), req.begin(), req.length());
                if (block == null) return;

                if (demoDelayMs > 0) {
                    try { Thread.sleep(demoDelayMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                }

                // Optional fault injection for demo & test suite
                if (corruptPieceChance > 0.0 && ThreadLocalRandom.current().nextDouble() < corruptPieceChance) {
                    byte[] corrupted = block.clone();
                    corrupted[0] ^= (byte) 0xFF;
                    block = corrupted;
                }
                conn.send(WireProtocol.encodePiece(req.index(), req.begin(), block));
            }
            case WireProtocol.MSG_PIECE -> {
                WireProtocol.PieceBlock pb = WireProtocol.decodePiece(msg.payload());
                conn.removePending(new PieceScheduler.BlockKey(pb.index(), pb.begin(), pb.data().length));
                chokeManager.recordBytesFromPeer(conn.remotePeerId, pb.data().length);

                Set<String> cancelTargets = scheduler.markBlockReceived(
                        pb.index(), pb.begin(), pb.data().length, conn.remotePeerId);
                for (String targetId : cancelTargets) {
                    PeerConnection other = peers.get(targetId);
                    if (other != null && other.alive) {
                        other.removePending(new PieceScheduler.BlockKey(pb.index(), pb.begin(), pb.data().length));
                        other.sendQuietly(WireProtocol.encodeCancel(pb.index(), pb.begin(), pb.data().length));
                    }
                }

                PieceManager.BlockResult res = pieceManager.addBlock(pb.index(), pb.begin(), pb.data());
                if (res == PieceManager.BlockResult.VERIFIED) {
                    scheduler.markPieceComplete(pb.index());
                    emit("VERIFIED", peerId + " verified piece #" + pb.index() + " (SHA-256 OK) ["
                            + pieceManager.getCompletedCount() + "/" + meta.getNumPieces() + "]");
                    broadcastHave(pb.index());
                    refreshAllInterests();
                    if (pieceManager.isComplete()) {
                        completionLatch.countDown();
                        emit("COMPLETE", peerId + " COMPLETED download! All " + meta.getNumPieces()
                                + " pieces SHA-256 verified — now SEEDING.");
                        if (!sentCompletedEvent) {
                            sentCompletedEvent = true;
                            ioExecutor.submit(() -> {
                                try { announceOnce("completed"); } catch (Exception ignored) {}
                            });
                        }
                    }
                } else if (res == PieceManager.BlockResult.CORRUPT) {
                    scheduler.resetPiece(pb.index());
                    for (PeerConnection c : peers.values()) {
                        c.clearPendingForPiece(pb.index());
                    }
                    int strikes = badStrikes.merge(conn.remotePeerId, 1, Integer::sum);
                    emit("BAD_PIECE", peerId + " REJECTED corrupt piece #" + pb.index()
                            + " from " + conn.remotePeerId + " (strike " + strikes + "/" + maxBadStrikes + ")");
                    if (strikes >= maxBadStrikes) {
                        bannedPeers.add(conn.remotePeerId);
                        List<Integer> purged = scheduler.purgeIncompleteFromPeer(conn.remotePeerId, pieceManager);
                        emit("BAN", peerId + " BANNED peer " + conn.remotePeerId
                                + " after " + strikes + " corrupt pieces (purged " + purged.size() + " tainted partials)");
                        conn.close();
                    }
                }

                if (!pieceManager.isComplete()) {
                    pumpPeerRequests(conn);
                }
            }
            case WireProtocol.MSG_CANCEL -> {
                // Synchronous block send completes immediately; nothing queued to cancel
            }
            default -> {
                // Ignore unknown extension message IDs cleanly
            }
        }
    }

    private int countUnchoked() {
        int c = 0;
        for (PeerConnection p : peers.values()) {
            if (p.alive && !p.amChoking) c++;
        }
        return c;
    }

    private void updateInterest(PeerConnection conn) {
        boolean want = !pieceManager.isComplete() && scheduler.isInterestedIn(conn.remotePeerId, pieceManager);
        if (want != conn.amInterested) {
            conn.amInterested = want;
            conn.sendQuietly(WireProtocol.encodeSimple(
                    want ? WireProtocol.MSG_INTERESTED : WireProtocol.MSG_NOT_INTERESTED));
        }
    }

    private void refreshAllInterests() {
        for (PeerConnection c : peers.values()) {
            if (c.alive) updateInterest(c);
        }
    }

    private void broadcastHave(int pieceIndex) {
        byte[] frame = WireProtocol.encodeHave(pieceIndex);
        for (PeerConnection c : peers.values()) {
            if (c.alive) c.sendQuietly(frame);
        }
    }

    private void pumpAllRequests() {
        if (!running || pieceManager.isComplete()) return;
        for (PeerConnection c : peers.values()) {
            if (c.alive && !c.peerChoking && c.amInterested) {
                pumpPeerRequests(c);
            }
        }
    }

    private void pumpPeerRequests(PeerConnection conn) {
        if (!running || !conn.alive || conn.peerChoking || !conn.amInterested || pieceManager.isComplete()) {
            return;
        }
        int slots = PIPELINE_DEPTH - conn.pendingCount();
        if (slots <= 0) return;
        List<PieceScheduler.BlockKey> toReq = scheduler.nextBlocksForPeer(conn.remotePeerId, pieceManager, slots);
        for (PieceScheduler.BlockKey bk : toReq) {
            conn.addPending(bk);
            conn.sendQuietly(WireProtocol.encodeRequest(bk.pieceIndex(), bk.begin(), bk.length()));
        }
    }

    private void evaluateChokes() {
        if (!running) return;
        Set<String> interested = new HashSet<>();
        for (PeerConnection c : peers.values()) {
            if (c.alive && c.peerInterested) {
                interested.add(c.remotePeerId);
            }
        }
        Set<String> unchoked = chokeManager.evaluate(interested, pieceManager.isComplete());
        for (PeerConnection c : peers.values()) {
            if (!c.alive) continue;
            boolean shouldChoke = !unchoked.contains(c.remotePeerId);
            if (shouldChoke != c.amChoking) {
                c.amChoking = shouldChoke;
                c.sendQuietly(WireProtocol.encodeSimple(
                        shouldChoke ? WireProtocol.MSG_CHOKE : WireProtocol.MSG_UNCHOKE));
            }
        }
    }

    private void announceLoop() {
        boolean first = true;
        while (running) {
            try {
                String event = first ? "started" : "";
                first = false;
                announceOnce(event);
            } catch (Exception ignored) {
            }
            try {
                long sleepMs = Math.max(1000L, Math.min(5000L, trackerIntervalSec * 1000L));
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void announceOnce(String event) throws IOException {
        String base = meta.getAnnounce();
        if (base == null || base.isBlank()) return;

        StringBuilder urlSb = new StringBuilder(base);
        urlSb.append(base.contains("?") ? "&" : "?");
        urlSb.append("info_hash=").append(enc(meta.getInfoHashHex()));
        urlSb.append("&peer_id=").append(enc(peerId));
        urlSb.append("&ip=").append(enc(advertiseIp));
        urlSb.append("&port=").append(listenPort);
        urlSb.append("&left=").append(pieceManager.getBytesLeft());
        urlSb.append("&uploaded=").append(pieceManager.getBytesUploaded());
        urlSb.append("&downloaded=").append(pieceManager.getBytesDownloaded());
        if (event != null && !event.isEmpty()) {
            urlSb.append("&event=").append(enc(event));
        }

        HttpURLConnection conn = (HttpURLConnection) new URL(urlSb.toString()).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout("stopped".equals(event) ? 800 : 2500);
        conn.setReadTimeout("stopped".equals(event) ? 800 : 2500);

        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            return;
        }
        byte[] body = conn.getInputStream().readAllBytes();
        conn.disconnect();

        if ("stopped".equals(event) || !running) return;

        Map<String, Object> resp = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
        int interval = (int) MapUtil.lng(resp, "interval", 3);
        if (interval >= 1) trackerIntervalSec = interval;

        Object rawPeers = resp.get("peers");
        if (rawPeers instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Map<String, Object> pm = (Map<String, Object>) m;
                String pid = MapUtil.str(pm, "peer_id", "");
                String ip = MapUtil.str(pm, "ip", "");
                int port = (int) MapUtil.lng(pm, "port", 0);
                if (!pid.isEmpty() && !ip.isEmpty() && port > 0
                        && !pid.equals(peerId)
                        && !bannedPeers.contains(pid)
                        && !peers.containsKey(pid)) {
                    connectToPeer(ip, port, pid);
                }
            }
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private void emit(String tag, String msg) {
        BiConsumer<String, String> l = this.eventListener;
        if (l != null) {
            try { l.accept(tag, msg); } catch (Exception ignored) {}
        }
    }

    private static final class PeerConnection {
        final String remotePeerId;
        final String remoteIp;
        final int remotePort;
        final boolean outbound;
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final Object sendLock = new Object();
        final Map<PieceScheduler.BlockKey, Long> pending = new ConcurrentHashMap<>();

        volatile boolean alive = true;
        volatile boolean amChoking = true;
        volatile boolean amInterested = false;
        volatile boolean peerChoking = true;
        volatile boolean peerInterested = false;

        PeerConnection(String remotePeerId, String remoteIp, int remotePort, boolean outbound,
                       Socket socket, DataInputStream in, DataOutputStream out) {
            this.remotePeerId = remotePeerId;
            this.remoteIp = remoteIp;
            this.remotePort = remotePort;
            this.outbound = outbound;
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        void send(byte[] frame) throws IOException {
            synchronized (sendLock) {
                if (!alive) return;
                out.write(frame);
                out.flush();
            }
        }

        void sendQuietly(byte[] frame) {
            try {
                send(frame);
            } catch (IOException e) {
                close();
            }
        }

        void addPending(PieceScheduler.BlockKey bk) {
            pending.put(bk, System.currentTimeMillis());
        }

        void removePending(PieceScheduler.BlockKey bk) {
            pending.remove(bk);
        }

        void clearPending() {
            pending.clear();
        }

        void clearPendingForPiece(int pieceIndex) {
            pending.keySet().removeIf(bk -> bk.pieceIndex() == pieceIndex);
        }

        int pendingCount() {
            long now = System.currentTimeMillis();
            pending.entrySet().removeIf(e -> (now - e.getValue()) > 3800L);
            return pending.size();
        }

        void close() {
            alive = false;
            pending.clear();
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
