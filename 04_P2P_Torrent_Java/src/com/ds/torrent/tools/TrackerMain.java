package com.ds.torrent.tools;

import com.ds.torrent.tracker.TrackerServer;

import java.awt.Desktop;
import java.net.URI;

/**
 * Standalone CLI entry point for running only the HTTP P2P Tracker Server.
 * Compatible with both Java and Python P2P Torrent peers.
 */
public final class TrackerMain {

    public static void main(String[] args) throws Exception {
        int port = 6880;
        boolean openBrowser = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> {
                    if (i + 1 < args.length) port = Integer.parseInt(args[++i]);
                }
                case "--open-browser" -> openBrowser = true;
                default -> { }
            }
        }

        TrackerServer tracker = new TrackerServer(port);
        tracker.start();

        String lanIp = TrackerServer.detectLanIp();
        System.out.println("============================================================");
        System.out.println("  Java P2P Torrent HTTP Tracker Server (Zero Dependencies)");
        System.out.println("============================================================");
        System.out.println("  Local Dashboard : http://127.0.0.1:" + port + "/swarms");
        System.out.println("  LAN Dashboard   : http://" + lanIp + ":" + port + "/swarms");
        System.out.println("  Announce URL    : http://" + lanIp + ":" + port + "/announce");
        System.out.println("  Protocol        : Compatible with Java & Python P2P peers");
        System.out.println("  Press Ctrl+C to stop the tracker.");
        System.out.println("============================================================");

        if (openBrowser) {
            try {
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().browse(URI.create("http://127.0.0.1:" + port + "/swarms"));
                }
            } catch (Exception ignored) {
            }
        }

        Runtime.getRuntime().addShutdownHook(new Thread(tracker::stop, "tracker-shutdown"));
        Thread.currentThread().join();
    }
}
