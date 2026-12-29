package com.ds.torrent.ui;

import com.ds.torrent.common.TorrentMeta;
import com.ds.torrent.peer.PeerNode;
import com.ds.torrent.tracker.TrackerServer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Stream;

/**
 * 1-Click 4-Peer Live Swarm Visualizer (Java Swing).
 *
 * Launches a real Tracker (:6880) and 4 real TCP PeerNodes:
 *   - Seeder-A (:6881) starts with the 1st half of pieces (0..7)
 *   - Seeder-B (:6882) starts with the 2nd half of pieces (8..15)
 *   - Leecher-1 (:6883) starts at 0%
 *   - Leecher-2 (:6884) starts at 0%
 *
 * Neither initial seeder has the complete file! All 4 peers discover each other
 * via the HTTP tracker and swarm concurrently until every peer reaches 100%
 * SHA-256 verified completion.
 */
public final class SwarmVisualizerFrame extends JFrame {

    private static final int TRACKER_PORT = 6880;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int MAX_LOG_LINES = 250;

    private final PeerCardPanel[] cards = new PeerCardPanel[4];
    private final JLabel fileInfoLabel;
    private final Theme.PillBadge swarmStatusBadge;
    private final JButton startBtn;
    private final JCheckBox corruptCheck;
    private final JCheckBox paceCheck;
    private final JTextPane logPane;

    private final Object lifecycleLock = new Object();
    private TrackerServer tracker;
    private final List<PeerNode> activePeers = new ArrayList<>();
    private Thread launchThread;
    private Path demoWorkspace;
    private int logLineCount = 0;
    private volatile boolean allDoneAnnounced = false;
    private final Timer pollTimer;

    public SwarmVisualizerFrame() {
        super("Java P2P Torrent — Live 4-Peer Swarm Visualizer");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1140, 790);
        setMinimumSize(new Dimension(980, 680));
        setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG_DARK);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        setContentPane(root);

        // ---- Clean Utility Header (no marketing subtitle soup) ----
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);

        JPanel titleBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        titleBox.setOpaque(false);
        titleBox.add(Theme.label("P2P Torrent Swarm", Theme.FONT_TITLE, Theme.TEXT_PRIMARY));
        swarmStatusBadge = new Theme.PillBadge("Ready", Theme.SLATE_BTN, Theme.TEXT_MUTED);
        titleBox.add(swarmStatusBadge);

        JPanel rightOpts = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        rightOpts.setOpaque(false);
        corruptCheck = Theme.checkBox("Inject 15% corrupt pieces", false);
        paceCheck = Theme.checkBox("Visual pace", true);
        rightOpts.add(corruptCheck);
        rightOpts.add(paceCheck);

        header.add(titleBox, BorderLayout.WEST);
        header.add(rightOpts, BorderLayout.EAST);

        // ---- Action Bar (1 primary + 2 quiet ghost controls) ----
        JPanel toolbar = new JPanel(new BorderLayout(10, 0));
        toolbar.setBackground(Theme.SURFACE);
        toolbar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.CARD_BORDER, 1),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));

        JPanel leftBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftBtns.setOpaque(false);

        startBtn = Theme.primaryButton("Restart 4-peer demo");
        JButton shareBtn = Theme.ghostButton("Share or download file...");
        JButton webBtn = Theme.ghostButton("Tracker web UI");

        leftBtns.add(startBtn);
        leftBtns.add(shareBtn);
        leftBtns.add(webBtn);

        toolbar.add(leftBtns, BorderLayout.WEST);
        toolbar.add(PeerCardPanel.buildLegendBar(), BorderLayout.EAST);

        // ---- Active File Telemetry Line ----
        JPanel infoStrip = new JPanel(new BorderLayout(10, 0));
        infoStrip.setOpaque(false);
        fileInfoLabel = Theme.label(
                "Payload: 1.00 MB (16 × 64 KB)   |   Seeder-A: pieces 0-7   |   Seeder-B: pieces 8-15",
                Theme.FONT_MONO_SM, Theme.TEXT_MUTED);
        infoStrip.add(fileInfoLabel, BorderLayout.CENTER);

        JPanel northContainer = new JPanel(new BorderLayout(0, 10));
        northContainer.setOpaque(false);
        northContainer.add(header, BorderLayout.NORTH);
        northContainer.add(toolbar, BorderLayout.CENTER);
        northContainer.add(infoStrip, BorderLayout.SOUTH);

        // ---- 2x2 Peer Cards Grid ----
        JPanel grid = new JPanel(new GridLayout(2, 2, 14, 14));
        grid.setOpaque(false);
        cards[0] = new PeerCardPanel("Seeder-A", 6881, "Starts with pieces 0..7 (50%)");
        cards[1] = new PeerCardPanel("Seeder-B", 6882, "Starts with pieces 8..15 (50%)");
        cards[2] = new PeerCardPanel("Leecher-1", 6883, "Starts at 0% — downloads from swarm");
        cards[3] = new PeerCardPanel("Leecher-2", 6884, "Starts at 0% — downloads from swarm");
        for (PeerCardPanel card : cards) {
            grid.add(card);
        }

        // ---- Live Event Log ----
        JPanel logWrap = new JPanel(new BorderLayout(0, 6));
        logWrap.setOpaque(false);
        logWrap.setPreferredSize(new Dimension(100, 175));
        logWrap.add(Theme.label("Live Swarm & SHA-256 Verification Log", Theme.FONT_HEADING, Theme.TEXT_PRIMARY), BorderLayout.NORTH);

        logPane = new JTextPane();
        logPane.setEditable(false);
        logPane.setBackground(Theme.INPUT_BG);
        logPane.setForeground(Theme.TEXT_PRIMARY);
        logPane.setFont(Theme.FONT_MONO);
        logPane.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        JScrollPane logScroll = new JScrollPane(logPane);
        logScroll.setBorder(BorderFactory.createLineBorder(Theme.CARD_BORDER, 1));
        logScroll.getViewport().setBackground(Theme.INPUT_BG);
        logWrap.add(logScroll, BorderLayout.CENTER);

        root.add(northContainer, BorderLayout.NORTH);
        root.add(grid, BorderLayout.CENTER);
        root.add(logWrap, BorderLayout.SOUTH);

        // Actions
        startBtn.addActionListener(e -> restartDemo());
        shareBtn.addActionListener(e -> ShareWizardApp.showWizardDialog(this));
        webBtn.addActionListener(e -> openTrackerBrowser());
        corruptCheck.addActionListener(e -> applyDynamicOptions());
        paceCheck.addActionListener(e -> applyDynamicOptions());

        pollTimer = new Timer(180, e -> refreshCards());
        pollTimer.start();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                pollTimer.stop();
                stopDemoSync();
            }
        });
    }

    /**
     * Exposes cards & log for visual layout verification.
     */
    public void populatePreviewState() {
        int[] sA = {2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0};
        int[] sB = {2, 1, 0, 0, 2, 2, 1, 0, 2, 2, 2, 2, 2, 2, 2, 2};
        int[] sL1 = {2, 2, 1, 0, 2, 0, 2, 1, 2, 2, 0, 2, 1, 0, 2, 0};
        int[] sL2 = {2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2};
        cards[0].updateTelemetry(new PeerNode.Telemetry("Seeder-A", 6881, "LEECHER", 10, 16, 62.5, 148.2, 312.6, 3, 0, 0, 0, 0, sA, false, false));
        cards[1].updateTelemetry(new PeerNode.Telemetry("Seeder-B", 6882, "LEECHER", 11, 16, 68.8, 172.4, 286.1, 3, 0, 0, 0, 0, sB, false, false));
        cards[2].updateTelemetry(new PeerNode.Telemetry("Leecher-1", 6883, "LEECHER", 9, 16, 56.3, 294.5, 118.0, 3, 2, 0, 0, 0, sL1, false, false));
        cards[3].updateTelemetry(new PeerNode.Telemetry("Leecher-2", 6884, "SEEDER", 16, 16, 100.0, 0.0, 240.3, 3, 0, 0, 0, 0, sL2, true, false));
        swarmStatusBadge.update("Swarming · 3/4 downloading", Theme.BLUE_BG, Theme.TEXT_PRIMARY);
        appendLog("INFO", "HTTP Tracker listening on http://127.0.0.1:6880/swarms");
        appendLog("PEER", "Leecher-1 <-> Seeder-A connected (handshake verified)");
        appendLog("VERIFIED", "Leecher-1 verified piece #6 (SHA-256 OK) [9/16]");
        appendLog("BAD_PIECE", "Leecher-1 REJECTED corrupt piece #12 from Seeder-A (strike 1/99) — re-fetching");
        appendLog("COMPLETE", "Leecher-2 COMPLETED download! All 16 pieces SHA-256 verified — now SEEDING.");
    }

    public void restartDemo() {
        startBtn.setEnabled(false);
        swarmStatusBadge.update("Starting...", Theme.AMBER_BG, new Color(0xFB, 0xBF, 0x24));
        clearLog();
        appendLog("INFO", "Preparing 1.00 MB demo file (16 pieces × 64 KB) and launching 4 TCP peers...");

        Thread t = new Thread(() -> {
            stopDemoSync();
            try {
                startDemoInternal();
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    appendLog("BAD_PIECE", "Failed to start demo: " + ex.getMessage());
                    swarmStatusBadge.update("START FAILED", Theme.AMBER_BG, Theme.RED);
                    startBtn.setEnabled(true);
                });
            }
        }, "swarm-demo-launcher");
        t.setDaemon(true);
        synchronized (lifecycleLock) {
            launchThread = t;
        }
        t.start();
    }

    private void startDemoInternal() throws IOException {
        Path baseDir = Path.of("demo_runtime");
        deleteDirectoryQuietly(baseDir);
        Files.createDirectories(baseDir);
        demoWorkspace = baseDir;

        // Generate deterministic 1 MB sample payload (16 pieces × 64 KB)
        Path sourceFile = baseDir.resolve("demo_sample_1mb.bin");
        byte[] payload = new byte[1_048_576];
        new Random(2026_04).nextBytes(payload);
        Files.write(sourceFile, payload);

        String announceUrl = "http://127.0.0.1:" + TRACKER_PORT + "/announce";
        Path torrentPath = baseDir.resolve("demo_sample_1mb.bin.p2ptorrent");
        TorrentMeta meta = TorrentMeta.createAndSave(
                sourceFile, announceUrl, TorrentMeta.DEFAULT_PIECE_LENGTH, TorrentMeta.DEFAULT_BLOCK_LENGTH, torrentPath);

        TrackerServer trk = new TrackerServer(TRACKER_PORT, 45_000L, 2);
        trk.start();

        int numPieces = meta.getNumPieces();
        int half = numPieces / 2;
        List<Integer> firstHalf = new ArrayList<>();
        List<Integer> secondHalf = new ArrayList<>();
        for (int i = 0; i < numPieces; i++) {
            if (i < half) firstHalf.add(i);
            else secondHalf.add(i);
        }

        PeerNode seederA = new PeerNode(meta, "Seeder-A", 6881, baseDir.resolve("seeder_a"), null, "127.0.0.1");
        seederA.getPieceManager().seedPartialSubset(sourceFile, firstHalf);

        PeerNode seederB = new PeerNode(meta, "Seeder-B", 6882, baseDir.resolve("seeder_b"), null, "127.0.0.1");
        seederB.getPieceManager().seedPartialSubset(sourceFile, secondHalf);

        PeerNode leecher1 = new PeerNode(meta, "Leecher-1", 6883, baseDir.resolve("leecher_1"), null, "127.0.0.1");
        PeerNode leecher2 = new PeerNode(meta, "Leecher-2", 6884, baseDir.resolve("leecher_2"), null, "127.0.0.1");

        List<PeerNode> newPeers = List.of(seederA, seederB, leecher1, leecher2);
        for (PeerNode p : newPeers) {
            p.setEventListener((tag, msg) -> SwingUtilities.invokeLater(() -> appendLog(tag, msg)));
        }

        synchronized (lifecycleLock) {
            this.tracker = trk;
            this.activePeers.clear();
            this.activePeers.addAll(newPeers);
            this.allDoneAnnounced = false;
        }

        applyDynamicOptions();

        for (PeerNode p : newPeers) {
            p.start();
        }

        String shortHash = meta.getInfoHashHex().substring(0, 12);
        SwingUtilities.invokeLater(() -> {
            fileInfoLabel.setText(String.format(Locale.US,
                    "%s (1.00 MB • %d pieces)  •  hash: %s...  •  Tracker :%d",
                    meta.getFileName(), numPieces, shortHash, TRACKER_PORT));
            swarmStatusBadge.update("Swarming live", Theme.BLUE_BG, Theme.TEXT_PRIMARY);
            appendLog("INFO", "Tracker live on http://127.0.0.1:" + TRACKER_PORT + "/swarms — info_hash=" + shortHash + "...");
            startBtn.setEnabled(true);
        });
    }

    private void applyDynamicOptions() {
        boolean injectCorrupt = corruptCheck.isSelected();
        int delay = paceCheck.isSelected() ? 28 : 0;
        synchronized (lifecycleLock) {
            for (int i = 0; i < activePeers.size(); i++) {
                PeerNode p = activePeers.get(i);
                p.setDemoDelayMs(delay);
                // Inject 15% corrupt blocks only on Seeder-A when toggled, and relax ban threshold
                // so the visual demo keeps showcasing SHA-256 rejection + recovery without stalling.
                p.setCorruptPieceChance(injectCorrupt && i == 0 ? 0.15 : 0.0);
                p.setMaxBadStrikes(injectCorrupt ? 99 : 3);
            }
        }
    }

    private void refreshCards() {
        List<PeerNode> snapshot;
        synchronized (lifecycleLock) {
            if (activePeers.isEmpty()) return;
            snapshot = new ArrayList<>(activePeers);
        }
        int completeCount = 0;
        for (int i = 0; i < Math.min(cards.length, snapshot.size()); i++) {
            PeerNode.Telemetry t = snapshot.get(i).telemetry();
            cards[i].updateTelemetry(t);
            if (t.complete()) completeCount++;
        }
        if (completeCount == snapshot.size() && !snapshot.isEmpty() && !allDoneAnnounced) {
            allDoneAnnounced = true;
            swarmStatusBadge.update("All 4 peers verified", Theme.TEAL_BG, Theme.TEAL_TEXT);
            appendLog("COMPLETE", "SWARM COMPLETE! All 4 peers independently verified full SHA-256 integrity!");
        }
    }

    private void stopDemoSync() {
        List<PeerNode> toStop;
        TrackerServer trk;
        synchronized (lifecycleLock) {
            toStop = new ArrayList<>(activePeers);
            activePeers.clear();
            trk = tracker;
            tracker = null;
        }
        for (PeerNode p : toStop) {
            try { p.stop(); } catch (Exception ignored) {}
        }
        if (trk != null) {
            try { trk.stop(); } catch (Exception ignored) {}
        }
    }

    private void openTrackerBrowser() {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI.create("http://127.0.0.1:" + TRACKER_PORT + "/swarms"));
            }
        } catch (Exception ex) {
            appendLog("INFO", "Open this URL in your browser: http://127.0.0.1:" + TRACKER_PORT + "/swarms");
        }
    }

    private void clearLog() {
        logPane.setText("");
        logLineCount = 0;
    }

    private void appendLog(String tag, String msg) {
        StyledDocument doc = logPane.getStyledDocument();
        Color color = switch (tag) {
            case "VERIFIED", "COMPLETE" -> Theme.GREEN;
            case "BAD_PIECE", "BAN" -> Theme.RED;
            case "PEER" -> Theme.ACCENT_CYAN;
            default -> Theme.TEXT_MUTED;
        };
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setForeground(attrs, color);
        if ("COMPLETE".equals(tag) || "BAN".equals(tag)) {
            StyleConstants.setBold(attrs, true);
        }

        String line = "[" + LocalTime.now().format(TIME_FMT) + "] [" + tag + "] " + msg + "\n";
        try {
            if (logLineCount >= MAX_LOG_LINES) {
                int firstNl = doc.getText(0, doc.getLength()).indexOf('\n');
                if (firstNl > 0) doc.remove(0, firstNl + 1);
            } else {
                logLineCount++;
            }
            doc.insertString(doc.getLength(), line, attrs);
            logPane.setCaretPosition(doc.getLength());
        } catch (BadLocationException ignored) {
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }

    public static void main(String[] args) {
        Theme.installLookAndFeel();
        SwingUtilities.invokeLater(() -> {
            SwarmVisualizerFrame frame = new SwarmVisualizerFrame();
            frame.setVisible(true);
            // Auto-start demo immediately on launch so non-techy users see action in 1 click!
            frame.restartDemo();
        });
    }
}
