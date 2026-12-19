package vn.hutech.nhom07.bt01.ui;

import vn.hutech.nhom07.bt01.model.PeerInfo;
import vn.hutech.nhom07.bt01.net.RegistryServer;
import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.util.AppLogger;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.SocketException;
import java.util.List;

/**
 * Giao diện độc lập cho Máy chủ đăng ký UDP (Registry Server) - Yêu cầu nâng cao BT01 Nhóm 07.
 */
public class RegistryServerFrame extends JFrame {

    private final AppLogger logger;
    private final RegistryServer registryServer;

    private JTextField txtPort;
    private JButton btnStart;
    private JButton btnStop;
    private JLabel lblStats;
    private DefaultTableModel tableModel;
    private JTextArea txtLog;

    public RegistryServerFrame(int defaultPort) {
        this.logger = new AppLogger("registry_nhom07");
        this.registryServer = new RegistryServer(logger);

        setTitle("BT01 - Nhóm 07 | UDP Registry Server (Header: " + ProtocolConstants.MAGIC_STRING + ")");
        setSize(860, 560);
        setMinimumSize(new Dimension(720, 440));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);

        initUi(defaultPort);
        wireEvents();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                registryServer.stop();
            }
        });
    }

    private void initUi(int defaultPort) {
        setLayout(new BorderLayout(8, 8));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        top.setBorder(BorderFactory.createTitledBorder("Điều khiển UDP Registry Server"));
        top.add(new JLabel("Cổng UDP:"));
        txtPort = new JTextField(String.valueOf(defaultPort), 6);
        top.add(txtPort);

        btnStart = new JButton("Khởi động Registry");
        btnStart.addActionListener(e -> startServer());
        btnStop = new JButton("Dừng");
        btnStop.setEnabled(false);
        btnStop.addActionListener(e -> stopServer());

        lblStats = new JLabel("Trạng thái: Đang dừng");
        top.add(btnStart);
        top.add(btnStop);
        top.add(lblStats);
        add(top, BorderLayout.NORTH);

        String[] cols = {"Peer ID", "Tên hiển thị", "Địa chỉ IP", "Cổng TCP", "Nguồn", "Cách đây (giây)"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable tblPeers = new JTable(tableModel);
        tblPeers.setRowHeight(24);

        txtLog = new JTextArea();
        txtLog.setEditable(false);
        txtLog.setFont(new Font("Monospaced", Font.PLAIN, 12));

        JSplitPane split = new JSplitPane(
                JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(tblPeers),
                new JScrollPane(txtLog));
        split.setDividerLocation(240);
        add(split, BorderLayout.CENTER);
    }

    private void wireEvents() {
        logger.addListener(line -> SwingUtilities.invokeLater(() -> {
            txtLog.append(line + "\n");
            txtLog.setCaretPosition(txtLog.getDocument().getLength());
        }));

        registryServer.setListener(peers -> SwingUtilities.invokeLater(() -> refreshTable(peers)));
    }

    private void startServer() {
        int port;
        try {
            port = Integer.parseInt(txtPort.getText().trim());
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Cổng UDP không hợp lệ.");
            return;
        }
        try {
            registryServer.startStandalone(port);
            btnStart.setEnabled(false);
            btnStop.setEnabled(true);
            txtPort.setEnabled(false);
            lblStats.setText("Đang chạy trên UDP " + port + " | Header: " + ProtocolConstants.MAGIC_STRING);
        } catch (SocketException ex) {
            JOptionPane.showMessageDialog(this,
                    "Không mở được cổng UDP " + port + ": " + ex.getMessage()
                            + "\n(Lưu ý: Nếu ứng dụng Peer đang dùng cổng 6071 trên cùng máy, hãy bật 'Registry tích hợp' trong PeerChatFrame!)",
                    "Lỗi mở cổng UDP", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopServer() {
        registryServer.stop();
        btnStart.setEnabled(true);
        btnStop.setEnabled(false);
        txtPort.setEnabled(true);
        lblStats.setText("Trạng thái: Đã dừng");
    }

    private void refreshTable(List<PeerInfo> peers) {
        long now = System.currentTimeMillis();
        tableModel.setRowCount(0);
        for (PeerInfo p : peers) {
            tableModel.addRow(new Object[]{
                    p.getPeerId(),
                    p.getDisplayName(),
                    p.getIpAddress(),
                    p.getTcpPort(),
                    p.getDiscoverySource(),
                    p.getIdleSeconds(now) + "s"
            });
        }
        lblStats.setText(String.format("Online: %d | Tổng gói xử lý: %d | Sai header G071 bị chặn: %d",
                peers.size(), registryServer.getTotalRequests(), registryServer.getInvalidMagicCount()));
    }
}
