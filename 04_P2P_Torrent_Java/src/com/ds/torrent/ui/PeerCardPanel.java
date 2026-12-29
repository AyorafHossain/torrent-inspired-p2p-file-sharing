package com.ds.torrent.ui;

import com.ds.torrent.peer.PeerNode;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.util.Locale;

/**
 * Crisp matte peer telemetry panel showing live transfer rates, peer state tag,
 * segmented BitTorrent piece map, and thin hairline progress bar.
 */
public final class PeerCardPanel extends JPanel {
    private static final long serialVersionUID = 1L;

    private final JLabel titleLabel;
    private final Theme.PillBadge roleBadge;
    private final JLabel statsLabel;
    private final JLabel faultLabel;
    private final PieceGridPanel gridPanel;
    private final ProgressStrip progressStrip;

    private int[] states = new int[16];
    private double progressPct = 0.0;
    private boolean complete = false;

    public PeerCardPanel(String initialName, int initialPort, String subtitleHint) {
        setLayout(new BorderLayout(0, 10));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);

        titleLabel = Theme.label(initialName + "  :" + initialPort, Theme.FONT_HEADING, Theme.TEXT_PRIMARY);
        roleBadge = new Theme.PillBadge("Waiting", Theme.SLATE_BTN, Theme.TEXT_MUTED);

        header.add(titleLabel, BorderLayout.WEST);
        header.add(roleBadge, BorderLayout.EAST);

        JPanel statsRow = new JPanel(new BorderLayout(8, 0));
        statsRow.setOpaque(false);
        statsLabel = Theme.label(subtitleHint, Theme.FONT_MONO_SM, Theme.TEXT_MUTED);
        faultLabel = Theme.label("", Theme.FONT_MONO_SM, Theme.RED);
        statsRow.add(statsLabel, BorderLayout.WEST);
        statsRow.add(faultLabel, BorderLayout.EAST);

        JPanel topBlock = new JPanel(new BorderLayout(0, 5));
        topBlock.setOpaque(false);
        topBlock.add(header, BorderLayout.NORTH);
        topBlock.add(statsRow, BorderLayout.SOUTH);

        gridPanel = new PieceGridPanel();
        progressStrip = new ProgressStrip();

        add(topBlock, BorderLayout.NORTH);
        add(gridPanel, BorderLayout.CENTER);
        add(progressStrip, BorderLayout.SOUTH);
    }

    public void updateTelemetry(PeerNode.Telemetry t) {
        titleLabel.setText(t.peerId() + "  :" + t.port());
        this.states = t.pieceStates() != null ? t.pieceStates() : new int[0];
        this.progressPct = t.percent();
        this.complete = t.complete();

        if (t.complete()) {
            roleBadge.update("Seeding · 100%", Theme.TEAL_BG, Theme.TEAL_TEXT);
        } else if (t.endgame()) {
            roleBadge.update(String.format(Locale.US, "Endgame · %.0f%%", t.percent()),
                    Theme.AMBER_BG, new Color(0xFB, 0xBF, 0x24));
        } else {
            roleBadge.update(String.format(Locale.US, "Downloading · %.0f%%", t.percent()),
                    Theme.BLUE_BG, Theme.TEXT_PRIMARY);
        }

        statsLabel.setText(String.format(Locale.US,
                "%d/%d pcs   ↓ %.1f KB/s   ↑ %.1f KB/s   %d peers",
                t.completedPieces(), t.totalPieces(), t.downKbps(), t.upKbps(), t.connectedPeers()));

        if (t.badPiecesRejected() > 0 || t.bannedCount() > 0) {
            String extra = t.bannedCount() > 0 ? " (" + t.bannedCount() + " banned)" : "";
            faultLabel.setText("Rejected: " + t.badPiecesRejected() + extra);
        } else {
            faultLabel.setText("");
        }

        gridPanel.repaint();
        progressStrip.repaint();
    }

    public void setIdleState(String name, int port, int pieceCount, String note) {
        titleLabel.setText(name + "  :" + port);
        roleBadge.update("Ready", Theme.SLATE_BTN, Theme.TEXT_MUTED);
        statsLabel.setText(note);
        faultLabel.setText("");
        this.states = new int[Math.max(1, pieceCount)];
        this.progressPct = 0.0;
        this.complete = false;
        gridPanel.repaint();
        progressStrip.repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(Theme.CARD_BG);
        g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
        g2.setColor(complete ? new Color(0x1F, 0x52, 0x4D) : Theme.CARD_BORDER);
        g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
        g2.dispose();
        super.paintComponent(g);
    }

    private final class PieceGridPanel extends JPanel {
        private static final long serialVersionUID = 1L;
        PieceGridPanel() {
            setOpaque(false);
            setPreferredSize(new Dimension(420, 68));
            setToolTipText("");
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            int n = states.length;
            if (n == 0) return null;
            int cols = computeCols(n);
            int rows = (n + cols - 1) / cols;
            int gap = 4;
            int cellW = Math.max(6, (getWidth() - (cols - 1) * gap) / cols);
            int cellH = Math.max(8, Math.min(26, (getHeight() - (rows - 1) * gap) / rows));
            int col = e.getX() / (cellW + gap);
            int row = e.getY() / (cellH + gap);
            int idx = row * cols + col;
            if (col >= 0 && col < cols && idx >= 0 && idx < n) {
                String st = switch (states[idx]) {
                    case 2 -> "Verified (SHA-256 ok)";
                    case 1 -> "Downloading";
                    default -> "Missing";
                };
                return "Piece #" + idx + " — " + st;
            }
            return null;
        }

        private int computeCols(int n) {
            if (n <= 16) return Math.max(1, n);
            if (n <= 64) return 16;
            return Math.min(32, (int) Math.ceil(Math.sqrt(n * 3.0)));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            int n = states.length;
            if (n == 0) return;

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int cols = computeCols(n);
            int rows = (n + cols - 1) / cols;
            int gap = n > 80 ? 2 : 4;
            int w = getWidth();
            int h = getHeight();
            int cellW = Math.max(4, (w - (cols - 1) * gap) / cols);
            int cellH = Math.max(6, Math.min(28, (h - (rows - 1) * gap) / rows));
            int totalGridH = rows * cellH + (rows - 1) * gap;
            int yOffset = Math.max(0, (h - totalGridH) / 2);

            for (int i = 0; i < n; i++) {
                int r = i / cols;
                int c = i % cols;
                int x = c * (cellW + gap);
                int y = yOffset + r * (cellH + gap);
                Color fill = switch (states[i]) {
                    case 2 -> Theme.TEAL;
                    case 1 -> Theme.YELLOW;
                    default -> Theme.TILE_EMPTY;
                };
                g2.setColor(fill);
                int arc = cellW >= 14 ? 4 : 2;
                g2.fillRoundRect(x, y, cellW, cellH, arc, arc);

                if (cellW >= 22 && cellH >= 18 && n <= 32) {
                    g2.setColor(states[i] == 0 ? Theme.TEXT_MUTED : Theme.BG_DARK);
                    g2.setFont(Theme.FONT_MONO_SM);
                    String num = String.valueOf(i);
                    int tw = g2.getFontMetrics().stringWidth(num);
                    int th = g2.getFontMetrics().getAscent();
                    g2.drawString(num, x + (cellW - tw) / 2, y + (cellH + th) / 2 - 2);
                }
            }
            g2.dispose();
        }
    }

    private final class ProgressStrip extends JPanel {
        private static final long serialVersionUID = 1L;
        ProgressStrip() {
            setOpaque(false);
            setPreferredSize(new Dimension(100, 4));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(Theme.INPUT_BG);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 4, 4);
            int fillW = (int) Math.round(getWidth() * Math.max(0.0, Math.min(100.0, progressPct)) / 100.0);
            if (fillW > 0) {
                g2.setColor(complete ? Theme.TEAL : Theme.YELLOW);
                g2.fillRoundRect(0, 0, fillW, getHeight(), 4, 4);
            }
            g2.dispose();
        }
    }

    public static JPanel buildLegendBar() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        p.setOpaque(false);
        p.add(legendItem("Missing", Theme.TILE_EMPTY));
        p.add(legendItem("In flight", Theme.YELLOW));
        p.add(legendItem("Verified", Theme.TEAL));
        return p;
    }

    private static JPanel legendItem(String text, Color swatch) {
        JPanel item = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        item.setOpaque(false);
        JPanel box = new JPanel() {
            private static final long serialVersionUID = 1L;
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(swatch);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 3, 3);
                g2.dispose();
            }
        };
        box.setOpaque(false);
        box.setPreferredSize(new Dimension(11, 11));
        item.add(box);
        JLabel lbl = Theme.label(text, Theme.FONT_SMALL, Theme.TEXT_MUTED);
        lbl.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
        item.add(lbl);
        return item;
    }
}
