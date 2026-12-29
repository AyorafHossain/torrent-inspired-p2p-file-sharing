package com.ds.torrent.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Precision Network Utility (Transmission / qBittorrent Pro inspired) visual system.
 * True matte charcoal surfaces (zero blue-slate template tint), crisp 1px hairlines,
 * Verified Teal primary accent, and restrained 1-primary + ghost-secondary action hierarchy.
 */
public final class Theme {

    public static final Color BG_DARK = new Color(0x14, 0x16, 0x19);
    public static final Color SURFACE = new Color(0x1B, 0x1E, 0x23);
    public static final Color CARD_BG = new Color(0x1E, 0x21, 0x27);
    public static final Color CARD_BORDER = new Color(0x2F, 0x34, 0x3E);
    public static final Color INPUT_BG = new Color(0x10, 0x12, 0x15);

    public static final Color TEXT_PRIMARY = new Color(0xF1, 0xF3, 0xF5);
    public static final Color TEXT_MUTED = new Color(0x8D, 0x95, 0xA2);

    public static final Color TEAL = new Color(0x14, 0xB8, 0xA6);
    public static final Color TEAL_DARK = new Color(0x0D, 0x94, 0x88);
    public static final Color TEAL_BG = new Color(0x13, 0x2E, 0x2C);
    public static final Color TEAL_TEXT = new Color(0x5E, 0xEA, 0xD4);

    public static final Color ACCENT_BLUE = TEAL_DARK;
    public static final Color ACCENT_CYAN = TEAL_TEXT;
    public static final Color GREEN = TEAL;
    public static final Color GREEN_BG = TEAL_BG;
    public static final Color BLUE_BG = new Color(0x23, 0x28, 0x32);
    public static final Color YELLOW = new Color(0xE5, 0xA0, 0x0D);
    public static final Color AMBER_BG = new Color(0x36, 0x29, 0x14);
    public static final Color RED = new Color(0xF4, 0x3F, 0x5E);
    public static final Color SLATE_BTN = new Color(0x26, 0x2A, 0x33);
    public static final Color TILE_EMPTY = new Color(0x2B, 0x30, 0x3A);

    public static final Font FONT_TITLE = new Font("Segoe UI", Font.BOLD, 18);
    public static final Font FONT_SUBTITLE = new Font("Segoe UI", Font.PLAIN, 12);
    public static final Font FONT_HEADING = new Font("Segoe UI", Font.BOLD, 13);
    public static final Font FONT_BODY = new Font("Segoe UI", Font.PLAIN, 13);
    public static final Font FONT_SMALL = new Font("Segoe UI", Font.PLAIN, 11);
    public static final Font FONT_MONO = new Font("Consolas", Font.PLAIN, 12);
    public static final Font FONT_MONO_SM = new Font("Consolas", Font.PLAIN, 11);
    public static final Font FONT_BADGE = new Font("Segoe UI", Font.BOLD, 11);

    private Theme() {
    }

    public static void installLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("OptionPane.background", CARD_BG);
        UIManager.put("Panel.background", BG_DARK);
        UIManager.put("OptionPane.messageForeground", TEXT_PRIMARY);
        UIManager.put("TabbedPane.background", SURFACE);
        UIManager.put("TabbedPane.foreground", TEXT_PRIMARY);
        UIManager.put("TabbedPane.selected", TEAL_DARK);
        UIManager.put("TabbedPane.contentAreaColor", CARD_BG);
    }

    public static JButton primaryButton(String text) {
        return new RoundedButton(text, TEAL_DARK, Color.WHITE, TEAL_DARK);
    }

    public static JButton ghostButton(String text) {
        return new RoundedButton(text, SURFACE, TEXT_PRIMARY, CARD_BORDER);
    }

    public static JButton dangerGhostButton(String text) {
        return new RoundedButton(text, SURFACE, RED, new Color(0x5A, 0x28, 0x34));
    }

    public static JButton button(String text, Color bg) {
        boolean isPrimary = bg.equals(TEAL_DARK) || bg.equals(TEAL) || bg.equals(RED);
        return new RoundedButton(text, bg, Color.WHITE, isPrimary ? bg : CARD_BORDER);
    }

    public static JCheckBox checkBox(String text, boolean selected) {
        JCheckBox cb = new JCheckBox(text, selected);
        cb.setOpaque(false);
        cb.setForeground(TEXT_MUTED);
        cb.setFont(FONT_SMALL);
        cb.setFocusPainted(false);
        cb.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return cb;
    }

    public static JTextField textField(String initial, int cols) {
        JTextField tf = new JTextField(initial, cols);
        tf.setBackground(INPUT_BG);
        tf.setForeground(TEXT_PRIMARY);
        tf.setCaretColor(TEAL_TEXT);
        tf.setFont(FONT_BODY);
        tf.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(CARD_BORDER, 1),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
        return tf;
    }

    public static JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font);
        l.setForeground(color);
        return l;
    }

    public static final class RoundedButton extends JButton {
        private static final long serialVersionUID = 1L;
        private Color baseBg;
        private final Color borderColor;
        private boolean hovered = false;
        private boolean pressed = false;

        public RoundedButton(String text, Color bg, Color fg, Color borderColor) {
            super(text);
            this.baseBg = bg;
            this.borderColor = borderColor;
            setFont(new Font("Segoe UI", bg.equals(SURFACE) ? Font.PLAIN : Font.BOLD, 12));
            setForeground(fg);
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(7, 14, 7, 14));

            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; pressed = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) { pressed = true; repaint(); }
                @Override public void mouseReleased(MouseEvent e) { pressed = false; repaint(); }
            });
        }

        public void setBaseBackground(Color c) {
            this.baseBg = c;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill = baseBg;
            if (!isEnabled()) {
                fill = new Color(0x28, 0x2C, 0x34);
            } else if (pressed) {
                fill = baseBg.darker();
            } else if (hovered) {
                fill = brighten(baseBg, 14);
            }
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
            g2.setColor(isEnabled() ? borderColor : CARD_BORDER);
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);

            g2.setColor(isEnabled() ? getForeground() : TEXT_MUTED);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int tx = (getWidth() - fm.stringWidth(getText())) / 2;
            int ty = (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
            g2.drawString(getText(), tx, ty);
            g2.dispose();
        }

        private static Color brighten(Color c, int delta) {
            return new Color(
                    Math.min(255, c.getRed() + delta),
                    Math.min(255, c.getGreen() + delta),
                    Math.min(255, c.getBlue() + delta));
        }
    }

    public static final class PillBadge extends JLabel {
        private static final long serialVersionUID = 1L;
        private Color pillBg;

        public PillBadge(String text, Color pillBg, Color fg) {
            super(text);
            this.pillBg = pillBg;
            setForeground(fg);
            setFont(FONT_BADGE);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(3, 9, 3, 9));
        }

        public void update(String text, Color bg, Color fg) {
            setText(text);
            this.pillBg = bg;
            setForeground(fg);
            revalidate();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(pillBg);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 6, 6);
            g2.dispose();
            super.paintComponent(g);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }
    }
}
