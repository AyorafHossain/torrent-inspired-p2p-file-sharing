package com.ds.torrent.tracker;

import com.ds.torrent.common.JsonCodec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Built-in zero-dependency JDK 17 HTTP Tracker Server (/announce, /scrape, /swarms HTML & JSON).
 * Coordinates peer discovery ONLY — zero file bytes ever flow through the tracker.
 */
public final class TrackerServer {

    public record PeerRecord(
            String peerId,
            String ip,
            int port,
            long left,
            long uploaded,
            long downloaded,
            long lastSeenMs) {

        public boolean isSeeder() { return left == 0L; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("peer_id", peerId);
            m.put("ip", ip);
            m.put("port", port);
            m.put("left", left);
            m.put("uploaded", uploaded);
            m.put("downloaded", downloaded);
            m.put("role", isSeeder() ? "seeder" : "leecher");
            return m;
        }
    }

    private final int port;
    private final long peerTtlMs;
    private final int intervalSec;
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, PeerRecord>> swarms = new ConcurrentHashMap<>();
    private final AtomicLong totalAnnounces = new AtomicLong();

    private HttpServer server;
    private ScheduledExecutorService reaper;

    public TrackerServer(int port, long peerTtlMs, int intervalSec) {
        this.port = port;
        this.peerTtlMs = Math.max(500L, peerTtlMs);
        this.intervalSec = Math.max(1, intervalSec);
    }

    public TrackerServer(int port) {
        this(port, 45_000L, 4);
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 64);
        server.createContext("/announce", this::handleAnnounce);
        server.createContext("/scrape", this::handleScrape);
        server.createContext("/swarms.json", this::handleSwarmsJson);
        server.createContext("/swarms", this::handleSwarms);
        server.createContext("/", this::handleSwarms);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "tracker-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();

        reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tracker-reaper");
            t.setDaemon(true);
            return t;
        });
        long periodMs = Math.max(500L, Math.min(5000L, peerTtlMs / 3L));
        reaper.scheduleAtFixedRate(this::pruneStale, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (reaper != null) {
            reaper.shutdownNow();
            reaper = null;
        }
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public int getPort() { return port; }

    public int pruneStale() {
        long now = System.currentTimeMillis();
        int removed = 0;
        for (Map.Entry<String, ConcurrentHashMap<String, PeerRecord>> e : swarms.entrySet()) {
            ConcurrentHashMap<String, PeerRecord> peers = e.getValue();
            for (Map.Entry<String, PeerRecord> pe : peers.entrySet()) {
                if ((now - pe.getValue().lastSeenMs()) > peerTtlMs) {
                    if (peers.remove(pe.getKey(), pe.getValue())) {
                        removed++;
                    }
                }
            }
            if (peers.isEmpty()) {
                swarms.remove(e.getKey(), peers);
            }
        }
        return removed;
    }

    private void handleAnnounce(HttpExchange ex) throws IOException {
        Map<String, String> qs = parseQuery(ex.getRequestURI().getRawQuery());
        String infoHash = qs.getOrDefault("info_hash", "").trim().toLowerCase(Locale.ROOT);
        String peerId = qs.getOrDefault("peer_id", "").trim();
        String event = qs.getOrDefault("event", "").trim().toLowerCase(Locale.ROOT);
        String explicitIp = qs.getOrDefault("ip", "").trim();

        int peerPort;
        long left, uploaded, downloaded;
        try {
            peerPort = Integer.parseInt(qs.getOrDefault("port", "0").trim());
            left = Math.max(0L, Long.parseLong(qs.getOrDefault("left", "0").trim()));
            uploaded = Math.max(0L, Long.parseLong(qs.getOrDefault("uploaded", "0").trim()));
            downloaded = Math.max(0L, Long.parseLong(qs.getOrDefault("downloaded", "0").trim()));
        } catch (NumberFormatException e) {
            sendJson(ex, 400, Map.of("error", "Invalid numeric query parameter"));
            return;
        }

        if (infoHash.isEmpty() || peerId.isEmpty() || peerPort <= 0) {
            sendJson(ex, 400, Map.of("error", "Missing info_hash, peer_id, or valid port"));
            return;
        }

        pruneStale();
        totalAnnounces.incrementAndGet();

        String remoteIp = ex.getRemoteAddress().getAddress().getHostAddress();
        String ip = explicitIp.isEmpty() ? remoteIp : explicitIp;

        if ("stopped".equals(event)) {
            ConcurrentHashMap<String, PeerRecord> swarm = swarms.get(infoHash);
            if (swarm != null) {
                swarm.remove(peerId);
                if (swarm.isEmpty()) swarms.remove(infoHash, swarm);
            }
            sendJson(ex, 200, Map.of("status", "stopped", "peers", List.of()));
            return;
        }

        ConcurrentHashMap<String, PeerRecord> swarm = swarms.computeIfAbsent(infoHash, k -> new ConcurrentHashMap<>());
        swarm.put(peerId, new PeerRecord(peerId, ip, peerPort, left, uploaded, downloaded, System.currentTimeMillis()));

        List<Map<String, Object>> peersOut = new ArrayList<>();
        int seeders = 0;
        for (PeerRecord pr : swarm.values()) {
            if (pr.isSeeder()) seeders++;
            if (!pr.peerId().equals(peerId)) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("peer_id", pr.peerId());
                pm.put("ip", pr.ip());
                pm.put("port", pr.port());
                pm.put("left", pr.left());
                peersOut.add(pm);
            }
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("interval", intervalSec);
        resp.put("complete", seeders);
        resp.put("incomplete", Math.max(0, swarm.size() - seeders));
        resp.put("peers", peersOut);
        sendJson(ex, 200, resp);
    }

    private void handleScrape(HttpExchange ex) throws IOException {
        pruneStale();
        Map<String, String> qs = parseQuery(ex.getRequestURI().getRawQuery());
        String ih = qs.getOrDefault("info_hash", "").trim().toLowerCase(Locale.ROOT);
        if (!ih.isEmpty()) {
            ConcurrentHashMap<String, PeerRecord> swarm = swarms.get(ih);
            int total = swarm == null ? 0 : swarm.size();
            int seeders = 0;
            if (swarm != null) {
                for (PeerRecord pr : swarm.values()) {
                    if (pr.isSeeder()) seeders++;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("info_hash", ih);
            m.put("complete", seeders);
            m.put("incomplete", total - seeders);
            m.put("peers", total);
            sendJson(ex, 200, m);
        } else {
            sendJson(ex, 200, snapshot());
        }
    }

    private void handleSwarmsJson(HttpExchange ex) throws IOException {
        pruneStale();
        sendJson(ex, 200, snapshot());
    }

    private void handleSwarms(HttpExchange ex) throws IOException {
        pruneStale();
        Map<String, String> qs = parseQuery(ex.getRequestURI().getRawQuery());
        if ("json".equalsIgnoreCase(qs.get("format"))) {
            sendJson(ex, 200, snapshot());
            return;
        }
        sendHtml(ex, 200, renderHtml());
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> swarmsOut = new LinkedHashMap<>();
        for (Map.Entry<String, ConcurrentHashMap<String, PeerRecord>> e : swarms.entrySet()) {
            int seeders = 0;
            List<Map<String, Object>> peers = new ArrayList<>();
            for (PeerRecord pr : e.getValue().values()) {
                if (pr.isSeeder()) seeders++;
                peers.add(pr.toMap());
            }
            Map<String, Object> sw = new LinkedHashMap<>();
            sw.put("complete", seeders);
            sw.put("incomplete", Math.max(0, peers.size() - seeders));
            sw.put("peers", peers);
            swarmsOut.put(e.getKey(), sw);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("tracker_port", port);
        root.put("total_announces", totalAnnounces.get());
        root.put("swarm_count", swarmsOut.size());
        root.put("swarms", swarmsOut);
        return root;
    }

    @SuppressWarnings("unchecked")
    private String renderHtml() {
        Map<String, Object> snap = snapshot();
        Map<String, Object> swMap = (Map<String, Object>) snap.get("swarms");
        StringBuilder rows = new StringBuilder();
        for (Map.Entry<String, Object> e : swMap.entrySet()) {
            String ih = e.getKey();
            Map<String, Object> info = (Map<String, Object>) e.getValue();
            List<Map<String, Object>> peers = (List<Map<String, Object>>) info.get("peers");
            StringBuilder pills = new StringBuilder();
            for (Map<String, Object> p : peers) {
                String role = String.valueOf(p.get("role"));
                pills.append("<span class='pill ").append(role).append("'>")
                        .append(escapeHtml(String.valueOf(p.get("peer_id"))))
                        .append(" (").append(escapeHtml(String.valueOf(p.get("ip"))))
                        .append(":").append(p.get("port")).append(" • ").append(role).append(")</span> ");
            }
            String shortIh = ih.length() > 16 ? ih.substring(0, 16) + "..." : ih;
            rows.append("<tr><td><code>").append(shortIh).append("</code></td>")
                    .append("<td>").append(info.get("complete")).append("</td>")
                    .append("<td>").append(info.get("incomplete")).append("</td>")
                    .append("<td>").append(pills.isEmpty() ? "<em>none</em>" : pills).append("</td></tr>");
        }
        if (rows.isEmpty()) {
            rows.append("<tr><td colspan='4' style='text-align:center;color:#94a3b8'>No active swarms yet. Start a seeder or demo!</td></tr>");
        }
        return "<!doctype html><html><head><meta charset='utf-8'><meta http-equiv='refresh' content='2'>"
                + "<title>P2P Torrent Tracker — Live Swarms</title>"
                + "<style>body{font-family:Segoe UI,system-ui,sans-serif;background:#141619;color:#f1f3f5;margin:32px;max-width:1040px}"
                + "h1{font-size:20px;font-weight:600;color:#f1f3f5;margin:0 0 6px}.sub{color:#8d95a2;font-size:13px;font-family:Consolas,monospace;margin-bottom:20px}"
                + "table{width:100%;border-collapse:collapse;background:#1e2127;border:1px solid #2f343e;border-radius:6px;overflow:hidden}"
                + "th,td{padding:11px 14px;border-bottom:1px solid #2f343e;text-align:left;font-size:13px}"
                + "th{background:#1b1e23;color:#8d95a2;font-weight:600;font-size:12px}"
                + ".pill{display:inline-block;padding:2px 8px;border-radius:4px;font-size:12px;font-family:Consolas,monospace;margin:2px}"
                + ".seeder{background:#132e2c;color:#5eead4}.leecher{background:#232832;color:#f1f3f5}"
                + "code{color:#e5a00d;font-family:Consolas,monospace}</style></head><body>"
                + "<h1>P2P Torrent Tracker</h1>"
                + "<div class='sub'>Port " + port + "  |  Announces: " + totalAnnounces.get()
                + "  |  Refresh: 2s  |  Java &amp; Python compatible</div>"
                + "<table><thead><tr><th>Info hash</th><th>Seeders</th><th>Leechers</th><th>Active peers</th></tr></thead>"
                + "<tbody>" + rows + "</tbody></table></body></html>";
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return out;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                out.put(k, v);
            }
        }
        return out;
    }

    private static void sendJson(HttpExchange ex, int status, Map<String, Object> bodyObj) throws IOException {
        byte[] bytes = JsonCodec.stringify(bodyObj).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendHtml(HttpExchange ex, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String detectLanIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return "127.0.0.1";
    }
}
