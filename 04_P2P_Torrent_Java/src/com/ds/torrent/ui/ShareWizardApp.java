package com.ds.torrent.ui;

import com.ds.torrent.common.TorrentMeta;
import com.ds.torrent.peer.PeerNode;
import com.ds.torrent.tracker.TrackerServer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Beginner-friendly point-and-click Share / Download Wizard for real multi-laptop
 * LAN transfers (compatible with both Java and Python P2P Torrent teammates!).
 */
public final class ShareWizardApp {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private ShareWizardApp() {
    }

    public static void main(String[] args) {
        Theme.installLookAndFeel();
        SwingUtilities.invokeLater(() -> showWizardDialog(null));
    }

    public static void showWizardDialog(JFrame owner) {
        JDialog dlg = new JDialog(owner, "Java P2P Torrent — Share or Download Any File", false);
        dlg.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dlg.setSize(680, 440);
        dlg.setLocationRelativeTo(owner);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG_DARK);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        dlg.setContentPane(root);

        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);
        titleBox.add(Theme.label("Share or Download Real Files Over Wi-Fi / LAN", Theme.FONT_TITLE, Theme.TEXT_PRIMARY));
        titleBox.add(Box.createVerticalStrut(3));
        titleBox.add(Theme.label(
                "Zero CLI commands required • Works between Java ↔ Java AND Java ↔ Python laptops!",
                Theme.FONT_SUBTITLE, Theme.ACCENT_CYAN));
        root.add(titleBox, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Theme.FONT_HEADING);
        tabs.addTab("  Share a File (Host Seeder)  ", buildShareTab(dlg));
        tabs.addTab("  Download a File (Join Swarm)  ", buildDownloadTab(dlg));
        root.add(tabs, BorderLayout.CENTER);

        dlg.setVisible(true);
    }

    private static JPanel buildShareTab(JDialog parent) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(Theme.CARD_BG);
        panel.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));

        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(6, 6, 6, 6);
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.WEST;

        String lanIp = TrackerServer.detectLanIp();

        JTextField fileField = Theme.textField("", 28);
        JButton browseBtn = Theme.button("Browse File...", Theme.SLATE_BTN);
        JTextField ipField = Theme.textField(lanIp, 16);
        JTextField trackerPortField = Theme.textField("6880", 8);
        JTextField peerPortField = Theme.textField("6881", 8);

        browseBtn.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(new File("."));
            fc.setDialogTitle("Select any file to share via P2P Torrent");
            if (fc.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                fileField.setText(fc.getSelectedFile().getAbsolutePath());
            }
        });

        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0;
        panel.add(Theme.label("File to Share:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(fileField, gc);
        gc.gridx = 2; gc.weightx = 0;
        panel.add(browseBtn, gc);

        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0;
        panel.add(Theme.label("Your Wi-Fi / LAN IP:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.gridwidth = 2; gc.weightx = 1;
        panel.add(ipField, gc);
        gc.gridwidth = 1;

        gc.gridx = 0; gc.gridy = 2; gc.weightx = 0;
        panel.add(Theme.label("Tracker Port:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(trackerPortField, gc);

        gc.gridx = 0; gc.gridy = 3; gc.weightx = 0;
        panel.add(Theme.label("Seeder Peer Port:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(peerPortField, gc);

        gc.gridx = 0; gc.gridy = 4; gc.gridwidth = 3;
        panel.add(Theme.label(
                "Tip: This starts a tracker + seeder and saves a .p2ptorrent file inside shared_torrents\\.",
                Theme.FONT_SMALL, Theme.TEXT_MUTED), gc);

        JButton startBtn = Theme.button("Create .p2ptorrent & Start Seeding", Theme.GREEN);
        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 6));
        btnRow.setOpaque(false);
        btnRow.add(startBtn);
        gc.gridx = 0; gc.gridy = 5; gc.gridwidth = 3;
        panel.add(btnRow, gc);

        startBtn.addActionListener(e -> {
            String pathStr = fileField.getText().trim();
            if (pathStr.isEmpty() || !Files.isRegularFile(Path.of(pathStr))) {
                JOptionPane.showMessageDialog(parent, "Please choose a valid file to share.", "Missing File", JOptionPane.WARNING_MESSAGE);
                return;
            }
            try {
                Path source = Path.of(pathStr).toAbsolutePath();
                String ip = ipField.getText().trim();
                if (ip.isEmpty()) ip = "127.0.0.1";
                int tPort = Integer.parseInt(trackerPortField.getText().trim());
                int pPort = Integer.parseInt(peerPortField.getText().trim());

                String announce = "http://" + ip + ":" + tPort + "/announce";
                Path sharedDir = Path.of("shared_torrents").toAbsolutePath();
                Files.createDirectories(sharedDir);
                Path torrentOut = sharedDir.resolve(source.getFileName().toString() + ".p2ptorrent");

                TorrentMeta meta = TorrentMeta.createAndSave(
                        source, announce, TorrentMeta.DEFAULT_PIECE_LENGTH, TorrentMeta.DEFAULT_BLOCK_LENGTH, torrentOut);

                TrackerServer tracker = new TrackerServer(tPort);
                tracker.start();

                String peerId = generateUniquePeerId("Seeder", ip);
                PeerNode node = new PeerNode(meta, peerId, pPort, source.getParent(), source, ip);
                node.start();

                openMonitorFrame(
                        "Seeding: " + meta.getFileName(),
                        node,
                        tracker,
                        torrentOut,
                        source.getParent(),
                        "Send this .p2ptorrent file to teammates (Java or Python): " + torrentOut);
                parent.dispose();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(parent, "Could not start seeding:\n" + ex.getMessage(),
                        "Error", JOptionPane.ERROR_MESSAGE);
            }
        });

        return panel;
    }

    private static JPanel buildDownloadTab(JDialog parent) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(Theme.CARD_BG);
        panel.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));

        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(6, 6, 6, 6);
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.WEST;

        String lanIp = TrackerServer.detectLanIp();
        int freePort = findFreePort(6885);

        JTextField torrentField = Theme.textField("", 28);
        JButton browseTorrentBtn = Theme.button("Choose .p2ptorrent...", Theme.SLATE_BTN);
        JTextField dlDirField = Theme.textField(Path.of("downloads").toAbsolutePath().toString(), 28);
        JButton browseDirBtn = Theme.button("Choose Folder...", Theme.SLATE_BTN);
        JTextField peerIdField = Theme.textField(generateUniquePeerId("Peer", lanIp), 18);
        JTextField portField = Theme.textField(String.valueOf(freePort), 8);

        browseTorrentBtn.addActionListener(e -> {
            File startDir = new File("shared_torrents").isDirectory() ? new File("shared_torrents") : new File(".");
            JFileChooser fc = new JFileChooser(startDir);
            fc.setDialogTitle("Select a .p2ptorrent file");
            fc.setFileFilter(new FileNameExtensionFilter("P2P Torrent Metadata (*.p2ptorrent)", "p2ptorrent"));
            if (fc.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                torrentField.setText(fc.getSelectedFile().getAbsolutePath());
            }
        });

        browseDirBtn.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(new File("."));
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (fc.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                dlDirField.setText(fc.getSelectedFile().getAbsolutePath());
            }
        });

        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0;
        panel.add(Theme.label(".p2ptorrent File:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(torrentField, gc);
        gc.gridx = 2; gc.weightx = 0;
        panel.add(browseTorrentBtn, gc);

        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0;
        panel.add(Theme.label("Save Download To:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(dlDirField, gc);
        gc.gridx = 2; gc.weightx = 0;
        panel.add(browseDirBtn, gc);

        gc.gridx = 0; gc.gridy = 2; gc.weightx = 0;
        panel.add(Theme.label("Your Peer ID:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(peerIdField, gc);

        gc.gridx = 0; gc.gridy = 3; gc.weightx = 0;
        panel.add(Theme.label("Local Peer Port:", Theme.FONT_BODY, Theme.TEXT_PRIMARY), gc);
        gc.gridx = 1; gc.weightx = 1;
        panel.add(portField, gc);

        gc.gridx = 0; gc.gridy = 4; gc.gridwidth = 3;
        panel.add(Theme.label(
                "Tip: Automatically resumes partial downloads via .bitfield.json and seeds verified pieces to teammates!",
                Theme.FONT_SMALL, Theme.TEXT_MUTED), gc);

        JButton joinBtn = Theme.button("Join Swarm & Start Downloading", Theme.ACCENT_BLUE);
        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 6));
        btnRow.setOpaque(false);
        btnRow.add(joinBtn);
        gc.gridx = 0; gc.gridy = 5; gc.gridwidth = 3;
        panel.add(btnRow, gc);

        joinBtn.addActionListener(e -> {
            String tStr = torrentField.getText().trim();
            if (tStr.isEmpty() || !Files.isRegularFile(Path.of(tStr))) {
                JOptionPane.showMessageDialog(parent, "Please select a valid .p2ptorrent file.", "Missing File", JOptionPane.WARNING_MESSAGE);
                return;
            }
            try {
                TorrentMeta meta = TorrentMeta.load(Path.of(tStr));
                Path dlDir = Path.of(dlDirField.getText().trim()).toAbsolutePath();
                Files.createDirectories(dlDir);
                String pid = peerIdField.getText().trim();
                if (pid.isEmpty()) pid = generateUniquePeerId("Peer", lanIp);
                int port = Integer.parseInt(portField.getText().trim());

                PeerNode node = new PeerNode(meta, pid, port, dlDir, null, lanIp);
                node.start();

                openMonitorFrame(
                        "Downloading: " + meta.getFileName(),
                        node,
                        null,
                        Path.of(tStr).toAbsolutePath(),
                        dlDir,
                        "Tracker: " + meta.getAnnounce() + "  •  Saving to: " + dlDir);
                parent.dispose();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(parent, "Could not join swarm:\n" + ex.getMessage(),
                        "Error", JOptionPane.ERROR_MESSAGE);
            }
        });

        return panel;
    }

    private static void openMonitorFrame(
            String title,
            PeerNode node,
            TrackerServer optionalTracker,
            Path torrentPath,
            Path folderToOpen,
            String bannerText) {
        JFrame frame = new JFrame("Java P2P Torrent — " + title);
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setSize(760, 520);
        frame.setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG_DARK);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        frame.setContentPane(root);

        JPanel top = new JPanel(new BorderLayout(0, 6));
        top.setOpaque(false);
        top.add(Theme.label(title, Theme.FONT_TITLE, Theme.TEXT_PRIMARY), BorderLayout.NORTH);
        top.add(Theme.label(bannerText, Theme.FONT_SMALL, Theme.ACCENT_CYAN), BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        actions.setOpaque(false);
        JButton openFolderBtn = Theme.button("Open Folder", Theme.SLATE_BTN);
        JButton copyTorrentBtn = Theme.button("Copy .p2ptorrent Path", Theme.ACCENT_BLUE);
        JButton stopBtn = Theme.button("Stop & Leave Swarm", Theme.RED);
        actions.add(openFolderBtn);
        actions.add(copyTorrentBtn);
        actions.add(stopBtn);
        top.add(actions, BorderLayout.SOUTH);

        PeerCardPanel card = new PeerCardPanel(node.getPeerId(), node.getListenPort(), "Connecting to tracker...");
        card.setPreferredSize(new Dimension(700, 175));

        JTextArea logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setBackground(Theme.INPUT_BG);
        logArea.setForeground(Theme.TEXT_PRIMARY);
        logArea.setFont(Theme.FONT_MONO);
        logArea.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.CARD_BORDER, 1));

        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setOpaque(false);
        center.add(card, BorderLayout.NORTH);
        center.add(scroll, BorderLayout.CENTER);

        root.add(top, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);

        node.setEventListener((tag, msg) -> SwingUtilities.invokeLater(() -> {
            logArea.append("[" + LocalTime.now().format(TIME_FMT) + "] [" + tag + "] " + msg + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }));

        Timer timer = new Timer(250, e -> card.updateTelemetry(node.telemetry()));
        timer.start();

        Runnable shutdown = () -> {
            timer.stop();
            new Thread(() -> {
                node.stop();
                if (optionalTracker != null) optionalTracker.stop();
            }, "peer-monitor-stop").start();
        };

        openFolderBtn.addActionListener(e -> {
            try {
                Path target = optionalTracker != null ? torrentPath.getParent() : folderToOpen;
                if (target != null && Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(target.toFile());
                }
            } catch (Exception ignored) {
            }
        });

        copyTorrentBtn.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                    new StringSelection(torrentPath.toString()), null);
            JOptionPane.showMessageDialog(frame, "Copied path:\n" + torrentPath, "Copied", JOptionPane.INFORMATION_MESSAGE);
        });

        stopBtn.addActionListener(e -> {
            shutdown.run();
            frame.dispose();
        });

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdown.run();
            }
        });

        frame.setVisible(true);
    }

    private static String generateUniquePeerId(String prefix, String ip) {
        String lastOctet = "0";
        if (ip != null && ip.contains(".")) {
            String[] parts = ip.split("\\.");
            lastOctet = parts[parts.length - 1];
        }
        int rand = ThreadLocalRandom.current().nextInt(0x1000, 0xFFFF);
        String id = String.format(Locale.ROOT, "%s-%s-%04x", prefix, lastOctet, rand);
        return id.length() > 20 ? id.substring(0, 20) : id;
    }

    private static int findFreePort(int preferredStart) {
        for (int p = preferredStart; p < preferredStart + 40; p++) {
            try (ServerSocket ss = new ServerSocket(p)) {
                return p;
            } catch (IOException ignored) {
            }
        }
        return preferredStart;
    }
}
