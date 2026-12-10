package battleship.ui;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Modal QR scanner dialog allowing a joining player to scan a BattleShip PvP room QR code
 * directly from the desktop screen, an image file, or the system clipboard.
 */
public final class QrScannerDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x081326);
    private static final Color BG_INNER = new Color(0x0E1D36);
    private static final Color BORDER_COL = new Color(0x1E3A5F);
    private static final Color TEXT_PRI = new Color(0xF8FAFC);
    private static final Color TEXT_MUTED = new Color(0x94A3B8);
    private static final Color ACCENT_CYAN = new Color(0x38BDF8);
    private static final Color ACCENT_GREEN = new Color(0x34D399);
    private static final Color ACCENT_WARN = new Color(0xFBBF24);
    private static final Color ACCENT_ERR = new Color(0xFB7185);

    private BufferedImage previewImage;
    private PvpRoomCode.DecodedEndpoint decodedEndpoint;

    private final JLabel statusLabel;
    private final JLabel codeValueLabel;
    private final JButton joinNowButton;
    private final JPanel previewCanvas;

    private QrScannerDialog(Window owner) {
        super(owner, "Quét Mã QR Vào Phòng Đấu", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setSize(470, 440);
        setResizable(false);
        setLocationRelativeTo(owner);

        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(BG_DARK);
        root.setBorder(new EmptyBorder(14, 16, 14, 16));

        JLabel title = new JLabel("QUÉT MÃ QR PHÒNG PVP");
        title.setFont(new Font("SansSerif", Font.BOLD, 15));
        title.setForeground(TEXT_PRI);
        JLabel sub = new JLabel("Quét QR đang hiển thị trên màn hình, chọn ảnh QR hoặc dán từ Clipboard");
        sub.setFont(new Font("SansSerif", Font.PLAIN, 11));
        sub.setForeground(TEXT_MUTED);
        JPanel header = new JPanel();
        header.setOpaque(false);
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.add(title);
        header.add(Box.createVerticalStrut(2));
        header.add(sub);
        root.add(header, BorderLayout.NORTH);

        // Center preview + action buttons
        JPanel center = new JPanel(new BorderLayout(0, 10));
        center.setOpaque(false);

        previewCanvas = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(BG_INNER);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 12, 12);
                g2.setColor(BORDER_COL);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 12, 12);
                if (previewImage != null) {
                    int pad = 12;
                    int availW = Math.max(20, w - pad * 2);
                    int availH = Math.max(20, h - pad * 2);
                    double scale = Math.min((double) availW / previewImage.getWidth(),
                            (double) availH / previewImage.getHeight());
                    int dw = Math.max(16, (int) Math.round(previewImage.getWidth() * scale));
                    int dh = Math.max(16, (int) Math.round(previewImage.getHeight() * scale));
                    g2.drawImage(previewImage, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
                } else {
                    g2.setColor(TEXT_MUTED);
                    g2.setFont(new Font("SansSerif", Font.PLAIN, 12));
                    String hint = "Chọn 1 trong 3 cách quét QR bên dưới";
                    int tw = g2.getFontMetrics().stringWidth(hint);
                    g2.drawString(hint, (w - tw) / 2, h / 2 + 4);
                }
                g2.dispose();
            }
        };
        previewCanvas.setOpaque(false);
        previewCanvas.setPreferredSize(new Dimension(0, 195));
        center.add(previewCanvas, BorderLayout.CENTER);

        JPanel scanBtns = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 2));
        scanBtns.setOpaque(false);
        JButton screenBtn = makeActionBtn("Quét Trên Màn Hình", new Color(0x0369A1), TEXT_PRI);
        screenBtn.addActionListener(e -> scanFromScreen());
        JButton fileBtn = makeActionBtn("Chọn Ảnh QR...", new Color(0x1E293B), ACCENT_CYAN);
        fileBtn.addActionListener(e -> scanFromFile());
        JButton clipBtn = makeActionBtn("Dán Từ Clipboard", new Color(0x1E293B), ACCENT_GREEN);
        clipBtn.addActionListener(e -> scanFromClipboard());
        scanBtns.add(screenBtn);
        scanBtns.add(fileBtn);
        scanBtns.add(clipBtn);

        JPanel infoBox = new JPanel();
        infoBox.setOpaque(true);
        infoBox.setBackground(BG_INNER);
        infoBox.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COL, 1, true),
                new EmptyBorder(8, 10, 8, 10)
        ));
        infoBox.setLayout(new BoxLayout(infoBox, BoxLayout.Y_AXIS));

        statusLabel = new JLabel("Chưa có dữ liệu QR.");
        statusLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));
        statusLabel.setForeground(TEXT_MUTED);
        codeValueLabel = new JLabel("Mã phòng: —");
        codeValueLabel.setFont(new Font("Monospaced", Font.BOLD, 14));
        codeValueLabel.setForeground(ACCENT_CYAN);
        infoBox.add(statusLabel);
        infoBox.add(Box.createVerticalStrut(3));
        infoBox.add(codeValueLabel);

        JPanel midBottom = new JPanel(new BorderLayout(0, 8));
        midBottom.setOpaque(false);
        midBottom.add(scanBtns, BorderLayout.NORTH);
        midBottom.add(infoBox, BorderLayout.CENTER);
        center.add(midBottom, BorderLayout.SOUTH);

        root.add(center, BorderLayout.CENTER);

        // Footer buttons
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setOpaque(false);
        JButton cancelBtn = makeActionBtn("Đóng", new Color(0x1E293B), TEXT_MUTED);
        cancelBtn.addActionListener(e -> {
            decodedEndpoint = null;
            dispose();
        });
        joinNowButton = makeActionBtn("Vào Phòng Ngay", new Color(0x059669), TEXT_PRI);
        joinNowButton.setEnabled(false);
        joinNowButton.addActionListener(e -> dispose());
        footer.add(cancelBtn);
        footer.add(joinNowButton);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
    }

    public static PvpRoomCode.DecodedEndpoint showDialog(Component parent) {
        Window win = parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
        QrScannerDialog dlg = new QrScannerDialog(win);
        dlg.setVisible(true);
        return dlg.decodedEndpoint;
    }

    private void scanFromScreen() {
        SoundEngine.playUiClick();
        setVisible(false);
        Timer delay = new Timer(180, ev -> {
            try {
                Robot robot = new Robot();
                String found = null;
                BufferedImage matchedScreen = null;
                GraphicsDevice[] devs = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
                for (GraphicsDevice gd : devs) {
                    Rectangle bounds = gd.getDefaultConfiguration().getBounds();
                    BufferedImage cap = robot.createScreenCapture(bounds);
                    String decoded = QrCodeUtil.decodeFromImage(cap);
                    if (decoded != null) {
                        found = decoded;
                        matchedScreen = cap;
                        break;
                    }
                }
                setVisible(true);
                if (found != null) {
                    applyDecodedPayload(found, matchedScreen, "Đã quét thấy QR trên màn hình!");
                } else {
                    statusLabel.setText("Không tìm thấy mã QR hợp lệ trên màn hình. Hãy đảm bảo QR đang hiện rõ.");
                    statusLabel.setForeground(ACCENT_WARN);
                    previewCanvas.repaint();
                }
            } catch (Exception ex) {
                setVisible(true);
                statusLabel.setText("Không thể chụp màn hình: " + ex.getMessage());
                statusLabel.setForeground(ACCENT_ERR);
            }
        });
        delay.setRepeats(false);
        delay.start();
    }

    private void scanFromFile() {
        SoundEngine.playUiClick();
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Chọn ảnh mã QR phòng BattleShip");
        fc.setFileFilter(new FileNameExtensionFilter("Ảnh QR (PNG, JPG, BMP)", "png", "jpg", "jpeg", "bmp"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = fc.getSelectedFile();
        try {
            BufferedImage img = ImageIO.read(file);
            if (img == null) {
                statusLabel.setText("Không đọc được file ảnh đã chọn.");
                statusLabel.setForeground(ACCENT_ERR);
                return;
            }
            previewImage = img;
            previewCanvas.repaint();
            String decoded = QrCodeUtil.decodeFromImage(img);
            if (decoded == null) {
                statusLabel.setText("Không nhận diện được mã QR trong ảnh này.");
                statusLabel.setForeground(ACCENT_WARN);
                return;
            }
            applyDecodedPayload(decoded, img, "Đã giải mã QR từ file ảnh!");
        } catch (Exception ex) {
            statusLabel.setText("Lỗi đọc ảnh: " + ex.getMessage());
            statusLabel.setForeground(ACCENT_ERR);
        }
    }

    private void scanFromClipboard() {
        SoundEngine.playUiClick();
        try {
            Transferable t = Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
            if (t == null) {
                statusLabel.setText("Clipboard hiện đang trống.");
                statusLabel.setForeground(ACCENT_WARN);
                return;
            }
            if (t.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                Image img = (Image) t.getTransferData(DataFlavor.imageFlavor);
                BufferedImage buf = new BufferedImage(img.getWidth(null), img.getHeight(null), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = buf.createGraphics();
                g.drawImage(img, 0, 0, null);
                g.dispose();
                String decoded = QrCodeUtil.decodeFromImage(buf);
                previewImage = buf;
                previewCanvas.repaint();
                if (decoded == null) {
                    statusLabel.setText("Ảnh trong Clipboard không chứa mã QR BattleShip hợp lệ.");
                    statusLabel.setForeground(ACCENT_WARN);
                    return;
                }
                applyDecodedPayload(decoded, buf, "Đã giải mã QR từ Clipboard!");
                return;
            }
            if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                String txt = (String) t.getTransferData(DataFlavor.stringFlavor);
                applyDecodedPayload(txt, null, "Đã đọc mã phòng từ Clipboard!");
                return;
            }
            statusLabel.setText("Clipboard không có ảnh hoặc văn bản mã phòng.");
            statusLabel.setForeground(ACCENT_WARN);
        } catch (Exception ex) {
            statusLabel.setText("Không đọc được Clipboard: " + ex.getMessage());
            statusLabel.setForeground(ACCENT_ERR);
        }
    }

    private void applyDecodedPayload(String raw, BufferedImage img, String okNote) {
        if (img != null) {
            previewImage = img;
            previewCanvas.repaint();
        }
        try {
            PvpRoomCode.DecodedEndpoint ep = PvpRoomCode.decode(raw);
            this.decodedEndpoint = ep;
            if (img == null) {
                previewImage = QrCodeUtil.encodeToImage(PvpRoomCode.toQrPayload(ep.hostIp(), ep.port()), 5, 3);
                previewCanvas.repaint();
            }
            statusLabel.setText(okNote);
            statusLabel.setForeground(ACCENT_GREEN);
            codeValueLabel.setText("Mã phòng: " + ep.roomCode() + "  (" + ep.hostIp() + ":" + ep.port() + ")");
            joinNowButton.setEnabled(true);
        } catch (IllegalArgumentException ex) {
            this.decodedEndpoint = null;
            joinNowButton.setEnabled(false);
            statusLabel.setText("Mã QR không thuộc phòng BattleShip: " + ex.getMessage());
            statusLabel.setForeground(ACCENT_ERR);
        }
    }

    private static JButton makeActionBtn(String text, Color bg, Color fg) {
        TacticalButton b = new TacticalButton(text, new Color(0x059669).equals(bg));
        b.setFont(new Font("SansSerif", Font.BOLD, 11));
        b.setForeground(fg);
        return b;
    }
}
