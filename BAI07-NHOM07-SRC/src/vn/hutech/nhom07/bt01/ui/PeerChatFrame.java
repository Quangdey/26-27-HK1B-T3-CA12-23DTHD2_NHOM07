package vn.hutech.nhom07.bt01.ui;

import vn.hutech.nhom07.bt01.model.ChatMessage;
import vn.hutech.nhom07.bt01.model.FileTransferStatus;
import vn.hutech.nhom07.bt01.model.NetworkInterfaceInfo;
import vn.hutech.nhom07.bt01.model.PeerInfo;
import vn.hutech.nhom07.bt01.net.BenchmarkService;
import vn.hutech.nhom07.bt01.net.NetworkInterfaceScanner;
import vn.hutech.nhom07.bt01.net.PeerDiscoveryService;
import vn.hutech.nhom07.bt01.net.TcpPeerService;
import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.util.AppLogger;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Giao diện chính Java Swing của ứng dụng BT01 - Nhóm 07:
 * Chat nhóm tự phát hiện thành viên (LAN Broadcast + Tailscale UDP Registry),
 * Chat 1-1 & nhóm qua TCP, truyền tệp SHA-256, giả lập mất gói 10% và module đo đạc CSV.
 */
public class PeerChatFrame extends JFrame {

    private static final String GROUP_KEY = "GROUP";

    private static final class ConversationEntry {
        final String key;
        final String label;
        final PeerInfo peer;

        ConversationEntry(String key, String label, PeerInfo peer) {
            this.key = key;
            this.label = label;
            this.peer = peer;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final String localPeerId;
    private final int tcpPort;
    private final int udpPort;
    private final AppLogger logger;
    private final PeerDiscoveryService discoveryService;
    private final TcpPeerService tcpService;
    private final BenchmarkService benchmarkService;
    private final ExecutorService uiWorkers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "UI-Task-Worker");
        t.setDaemon(true);
        return t;
    });

    // State
    private final Map<String, List<ChatMessage>> conversations = new ConcurrentHashMap<>();
    private final Map<String, FileTransferStatus> fileTransfers = new LinkedHashMap<>();
    private volatile List<PeerInfo> currentPeers = new ArrayList<>();
    private volatile String selectedConversationKey = GROUP_KEY;
    private volatile long lastUdpSent;
    private volatile long lastUdpRecv;
    private volatile long lastUdpInvalid;
    private volatile long lastSimDrop;
    private volatile long lastTcpInvalid;

    // Top bar components
    private JTextField txtDisplayName;
    private JComboBox<String> cboLocalIp;
    private JCheckBox chkBroadcast;
    private JTextField txtRegistryHost;
    private JTextField txtRegistryPort;
    private JCheckBox chkEmbeddedRegistry;
    private JCheckBox chkSimLoss;
    private JTextField txtSimLossPct;

    // Tab 1: Chat
    private DefaultListModel<ConversationEntry> peerListModel;
    private JList<ConversationEntry> lstPeers;
    private JLabel lblChatTarget;
    private JTextArea txtChatArea;
    private JTextField txtMessageInput;
    private JButton btnSendMsg;
    private JButton btnQuickSendFile;

    // Tab 2: Network Interfaces
    private DefaultTableModel netTableModel;
    private JLabel lblNetSummary;

    // Tab 3: File transfer
    private JComboBox<PeerInfo> cboFilePeer;
    private JTextField txtSelectedFile;
    private File selectedFileToSend;
    private JLabel lblDownloadDir;
    private JProgressBar progressFile;
    private JLabel lblFileDetail;
    private DefaultTableModel fileTableModel;

    // Tab 4: Benchmark
    private JTextField txtBenchHost;
    private JTextField txtBenchTcpPort;
    private JTextField txtBenchUdpPort;
    private JTextField txtBenchCount;
    private JTextField txtBenchCondition;
    private JLabel lblBenchProgress;
    private JTextArea txtBenchOutput;

    // Tab 5: Logs
    private JTextArea txtLogArea;

    // Status bar
    private JLabel lblStatusBar;

    public PeerChatFrame(String initialName, int tcpPort, int udpPort) {
        this.localPeerId = UUID.randomUUID().toString().substring(0, 8);
        this.tcpPort = tcpPort;
        this.udpPort = udpPort;
        this.logger = new AppLogger("peer_nhom07");

        String defaultName = (initialName != null && !initialName.trim().isEmpty())
                ? initialName.trim()
                : resolveDefaultHostName();

        List<NetworkInterfaceInfo> scanned = new ArrayList<>();
        try {
            scanned = NetworkInterfaceScanner.scanAll();
        } catch (SocketException ignored) {
        }
        String preferredIp = NetworkInterfaceScanner.choosePreferredLocalIp(scanned);

        this.discoveryService = new PeerDiscoveryService(
                localPeerId, defaultName, preferredIp, tcpPort, udpPort, logger);
        this.tcpService = new TcpPeerService(localPeerId, defaultName, tcpPort, logger);
        this.benchmarkService = new BenchmarkService(logger);

        setTitle("BT01 - Nhóm 07 | Chat Nhóm Tự Phát Hiện Thành Viên (TCP "
                + tcpPort + " / UDP " + udpPort + " / Header " + ProtocolConstants.MAGIC_STRING + ")");
        setSize(1180, 760);
        setMinimumSize(new Dimension(980, 640));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);

        initUi(defaultName, scanned, preferredIp);
        wireCallbacks();
        startNetworkServices();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownAndExit();
            }
        });
    }

    private void initUi(String defaultName, List<NetworkInterfaceInfo> scanned, String preferredIp) {
        setLayout(new BorderLayout(6, 6));

        add(buildTopConfigPanel(defaultName, scanned, preferredIp), BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(new Font("SansSerif", Font.BOLD, 13));
        tabs.addTab("1. Chat 1-1 & Nhóm (TCP)", buildChatTab());
        tabs.addTab("2. Giao diện mạng (NetworkInterface)", buildNetworkTab(scanned));
        tabs.addTab("3. Truyền tệp & SHA-256", buildFileTab());
        tabs.addTab("4. Đo đạc & Kiểm thử (CSV)", buildBenchmarkTab());
        tabs.addTab("5. Nhật ký hệ thống (Logs)", buildLogTab());
        add(tabs, BorderLayout.CENTER);

        lblStatusBar = new JLabel("Đang khởi tạo dịch vụ mạng...");
        lblStatusBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Color.LIGHT_GRAY),
                BorderFactory.createEmptyBorder(5, 10, 5, 10)));
        lblStatusBar.setFont(new Font("SansSerif", Font.PLAIN, 12));
        add(lblStatusBar, BorderLayout.SOUTH);
    }

    private JPanel buildTopConfigPanel(String defaultName, List<NetworkInterfaceInfo> scanned, String preferredIp) {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(6, 8, 2, 8),
                BorderFactory.createTitledBorder("Cấu hình Nhóm 07 (Tailscale VPN / LAN | Header: G071 | TCP: "
                        + tcpPort + " | UDP: " + udpPort + ")")));

        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(3, 5, 3, 5);
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.gridy = 0;

        // Hàng 1: Tên, IP quảng bá, nút cập nhật, nút mở Registry độc lập
        gc.gridx = 0;
        wrapper.add(new JLabel("Tên hiển thị:"), gc);

        txtDisplayName = new JTextField(defaultName, 14);
        gc.gridx = 1;
        gc.weightx = 0.25;
        wrapper.add(txtDisplayName, gc);

        gc.gridx = 2;
        gc.weightx = 0;
        wrapper.add(new JLabel("IP quảng bá:"), gc);

        cboLocalIp = new JComboBox<>();
        populateLocalIpCombo(scanned, preferredIp);
        gc.gridx = 3;
        gc.weightx = 0.35;
        wrapper.add(cboLocalIp, gc);

        JButton btnApplyIdentity = new JButton("Cập nhật");
        btnApplyIdentity.addActionListener(e -> applyIdentityConfig());
        gc.gridx = 4;
        gc.weightx = 0;
        wrapper.add(btnApplyIdentity, gc);

        JButton btnOpenRegistryWindow = new JButton("Mở Registry Độc Lập...");
        btnOpenRegistryWindow.setToolTipText("Mở cửa sổ UDP Registry Server độc lập (nếu dùng cổng riêng hoặc máy thứ 3)");
        btnOpenRegistryWindow.addActionListener(e -> {
            RegistryServerFrame regFrame = new RegistryServerFrame(ProtocolConstants.DEFAULT_UDP_PORT);
            regFrame.setVisible(true);
        });
        gc.gridx = 5;
        gc.gridwidth = 2;
        wrapper.add(btnOpenRegistryWindow, gc);

        // Hàng 2: Broadcast LAN, Registry Tailscale, Embedded Registry, Giả lập mất gói 10%
        gc.gridy = 1;
        gc.gridwidth = 1;
        gc.weightx = 0;

        chkBroadcast = new JCheckBox("UDP Broadcast (3s)", true);
        chkBroadcast.addActionListener(e -> discoveryService.setBroadcastEnabled(chkBroadcast.isSelected()));
        gc.gridx = 0;
        wrapper.add(chkBroadcast, gc);

        JPanel regPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        regPanel.add(new JLabel("Registry IP:"));
        txtRegistryHost = new JTextField(12);
        txtRegistryHost.setToolTipText("Nhập IP Tailscale 100.x.y.z của máy chạy Registry Server");
        regPanel.add(txtRegistryHost);
        regPanel.add(new JLabel("Cổng:"));
        txtRegistryPort = new JTextField(String.valueOf(ProtocolConstants.DEFAULT_UDP_PORT), 4);
        regPanel.add(txtRegistryPort);
        JButton btnApplyReg = new JButton("Kết nối Registry");
        btnApplyReg.addActionListener(e -> applyRegistryConfig());
        regPanel.add(btnApplyReg);

        gc.gridx = 1;
        gc.gridwidth = 3;
        gc.weightx = 0.6;
        wrapper.add(regPanel, gc);

        chkEmbeddedRegistry = new JCheckBox("Bật Registry tích hợp (UDP " + udpPort + ")", false);
        chkEmbeddedRegistry.setToolTipText("Bật trên 1 máy (ví dụ Máy A) để vừa chat vừa làm UDP Registry ngay trên cổng 6071");
        chkEmbeddedRegistry.addActionListener(e ->
                discoveryService.setEmbeddedRegistryEnabled(chkEmbeddedRegistry.isSelected()));
        gc.gridx = 4;
        gc.gridwidth = 1;
        gc.weightx = 0;
        wrapper.add(chkEmbeddedRegistry, gc);

        JPanel lossPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        chkSimLoss = new JCheckBox("Giả lập mất gói UDP:", false);
        chkSimLoss.setForeground(new Color(165, 30, 30));
        txtSimLossPct = new JTextField(String.valueOf((int) ProtocolConstants.DEFAULT_SIMULATED_LOSS_PERCENT), 3);
        lossPanel.add(chkSimLoss);
        lossPanel.add(txtSimLossPct);
        lossPanel.add(new JLabel("%"));
        chkSimLoss.addActionListener(e -> applySimulatedLoss());
        txtSimLossPct.addActionListener(e -> applySimulatedLoss());

        gc.gridx = 5;
        gc.gridwidth = 2;
        wrapper.add(lossPanel, gc);

        return wrapper;
    }

    private JPanel buildChatTab() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        // Left: Danh sách thành viên
        peerListModel = new DefaultListModel<>();
        peerListModel.addElement(new ConversationEntry(GROUP_KEY, "[# NHÓM CHUNG - Tất cả thành viên]", null));

        lstPeers = new JList<>(peerListModel);
        lstPeers.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        lstPeers.setSelectedIndex(0);
        lstPeers.setFont(new Font("SansSerif", Font.PLAIN, 13));
        lstPeers.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                ConversationEntry sel = lstPeers.getSelectedValue();
                if (sel != null) {
                    selectedConversationKey = sel.key;
                    refreshChatDisplay();
                }
            }
        });

        JPanel leftPanel = new JPanel(new BorderLayout(4, 4));
        leftPanel.setBorder(BorderFactory.createTitledBorder("Thành viên trực tuyến (tự xóa sau >10s mất tín hiệu)"));
        leftPanel.add(new JScrollPane(lstPeers), BorderLayout.CENTER);

        JButton btnScanNow = new JButton("Báo danh / Quét ngay");
        btnScanNow.addActionListener(e -> discoveryService.triggerImmediateDiscovery());
        leftPanel.add(btnScanNow, BorderLayout.SOUTH);
        leftPanel.setPreferredSize(new Dimension(340, 400));

        // Right: Chat area
        JPanel rightPanel = new JPanel(new BorderLayout(6, 6));
        lblChatTarget = new JLabel("Đang chọn: [# NHÓM CHUNG - Gửi qua TCP tới mọi thành viên online]");
        lblChatTarget.setFont(new Font("SansSerif", Font.BOLD, 13));
        lblChatTarget.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        rightPanel.add(lblChatTarget, BorderLayout.NORTH);

        txtChatArea = new JTextArea();
        txtChatArea.setEditable(false);
        txtChatArea.setLineWrap(true);
        txtChatArea.setWrapStyleWord(true);
        txtChatArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        rightPanel.add(new JScrollPane(txtChatArea), BorderLayout.CENTER);

        JPanel inputPanel = new JPanel(new BorderLayout(6, 0));
        txtMessageInput = new JTextField();
        txtMessageInput.setFont(new Font("SansSerif", Font.PLAIN, 13));
        txtMessageInput.addActionListener(e -> sendCurrentChatMessage());

        JPanel btnGroup = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        btnQuickSendFile = new JButton("Gửi tệp (SHA-256)...");
        btnQuickSendFile.addActionListener(e -> quickSendFileFromChat());
        btnSendMsg = new JButton("Gửi tin (TCP)");
        btnSendMsg.addActionListener(e -> sendCurrentChatMessage());
        btnGroup.add(btnQuickSendFile);
        btnGroup.add(btnSendMsg);

        inputPanel.add(txtMessageInput, BorderLayout.CENTER);
        inputPanel.add(btnGroup, BorderLayout.EAST);
        rightPanel.add(inputPanel, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel);
        split.setDividerLocation(350);
        panel.add(split, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildNetworkTab(List<NetworkInterfaceInfo> initialList) {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        String[] cols = {
                "Tên giao diện", "Mô tả (DisplayName)", "Trạng thái",
                "IPv4/IPv6", "Địa chỉ IP", "Prefix", "Địa chỉ Broadcast", "Phân loại"
        };
        netTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable tblNet = new JTable(netTableModel);
        tblNet.setRowHeight(24);
        tblNet.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        fillNetworkTable(initialList);

        JPanel top = new JPanel(new BorderLayout());
        lblNetSummary = new JLabel("Đã quét " + initialList.size() + " địa chỉ IP từ NetworkInterface.");
        JButton btnRescan = new JButton("Quét lại giao diện mạng");
        btnRescan.addActionListener(e -> rescanNetworkInterfaces());
        top.add(lblNetSummary, BorderLayout.WEST);
        top.add(btnRescan, BorderLayout.EAST);

        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(tblNet), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildFileTab() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel control = new JPanel(new GridBagLayout());
        control.setBorder(BorderFactory.createTitledBorder("Gửi tệp tin cậy qua TCP (32 KB/chunk + Kiểm tra SHA-256)"));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(4, 5, 4, 5);
        gc.fill = GridBagConstraints.HORIZONTAL;

        gc.gridy = 0;
        gc.gridx = 0;
        control.add(new JLabel("Thành viên nhận:"), gc);

        cboFilePeer = new JComboBox<>();
        gc.gridx = 1;
        gc.weightx = 0.4;
        control.add(cboFilePeer, gc);

        gc.gridx = 2;
        gc.weightx = 0;
        control.add(new JLabel("Tệp gửi:"), gc);

        txtSelectedFile = new JTextField(24);
        txtSelectedFile.setEditable(false);
        gc.gridx = 3;
        gc.weightx = 0.5;
        control.add(txtSelectedFile, gc);

        JButton btnBrowse = new JButton("Chọn tệp...");
        btnBrowse.addActionListener(e -> chooseFileToSend());
        gc.gridx = 4;
        gc.weightx = 0;
        control.add(btnBrowse, gc);

        JButton btnSendFile = new JButton("Gửi tệp ngay");
        btnSendFile.addActionListener(e -> startFileSendFromTab());
        gc.gridx = 5;
        control.add(btnSendFile, gc);

        gc.gridy = 1;
        gc.gridx = 0;
        control.add(new JLabel("Thư mục lưu nhận:"), gc);

        lblDownloadDir = new JLabel(tcpService.getDownloadDirectory().getAbsolutePath());
        gc.gridx = 1;
        gc.gridwidth = 3;
        control.add(lblDownloadDir, gc);

        JButton btnChangeDir = new JButton("Đổi thư mục...");
        btnChangeDir.addActionListener(e -> chooseDownloadDir());
        gc.gridx = 4;
        gc.gridwidth = 1;
        control.add(btnChangeDir, gc);

        JButton btnOpenDir = new JButton("Mở thư mục");
        btnOpenDir.addActionListener(e -> openDirectory(tcpService.getDownloadDirectory()));
        gc.gridx = 5;
        control.add(btnOpenDir, gc);

        // Progress bar area
        JPanel progPanel = new JPanel(new BorderLayout(4, 4));
        progPanel.setBorder(BorderFactory.createTitledBorder("Tiến trình phiên gần nhất"));
        progressFile = new JProgressBar(0, 100);
        progressFile.setStringPainted(true);
        progressFile.setString("Chưa có phiên truyền tệp");
        lblFileDetail = new JLabel("SHA-256: (chưa có dữ liệu)");
        lblFileDetail.setFont(new Font("Monospaced", Font.PLAIN, 12));
        progPanel.add(progressFile, BorderLayout.NORTH);
        progPanel.add(lblFileDetail, BorderLayout.SOUTH);

        JPanel northWrap = new JPanel(new BorderLayout(6, 6));
        northWrap.add(control, BorderLayout.NORTH);
        northWrap.add(progPanel, BorderLayout.SOUTH);
        panel.add(northWrap, BorderLayout.NORTH);

        String[] cols = {
                "ID", "Chiều", "Đối tác", "Tên tệp", "Kích thước", "Tiến độ", "Tốc độ", "Trạng thái & SHA-256"
        };
        fileTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable tblFiles = new JTable(fileTableModel);
        tblFiles.setRowHeight(24);
        panel.add(new JScrollPane(tblFiles), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildBenchmarkTab() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new BorderLayout(6, 6));

        JPanel params = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        params.setBorder(BorderFactory.createTitledBorder("Tham số đo đạc thực nghiệm (System.nanoTime + Xuất CSV)"));
        params.add(new JLabel("IP đích (Tailscale/LAN):"));
        txtBenchHost = new JTextField("127.0.0.1", 13);
        params.add(txtBenchHost);

        JButton btnUseSelectedPeer = new JButton("Lấy IP từ Peer đang chọn");
        btnUseSelectedPeer.addActionListener(e -> fillBenchmarkHostFromSelectedPeer());
        params.add(btnUseSelectedPeer);

        params.add(new JLabel("TCP:"));
        txtBenchTcpPort = new JTextField(String.valueOf(ProtocolConstants.DEFAULT_TCP_PORT), 5);
        params.add(txtBenchTcpPort);

        params.add(new JLabel("UDP:"));
        txtBenchUdpPort = new JTextField(String.valueOf(ProtocolConstants.DEFAULT_UDP_PORT), 5);
        params.add(txtBenchUdpPort);

        params.add(new JLabel("Số gói/lần:"));
        txtBenchCount = new JTextField("100", 5);
        params.add(txtBenchCount);

        params.add(new JLabel("Nhãn đo:"));
        txtBenchCondition = new JTextField("0pct_lan1", 12);
        params.add(txtBenchCondition);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton btnUdpProbe = new JButton("1. Đo UDP Probe (RTT/Loss)");
        btnUdpProbe.addActionListener(e -> runBenchUdpProbe());

        JButton btnTcpKeepAlive = new JButton("2. Đo TCP Probe (Duy trì)");
        btnTcpKeepAlive.addActionListener(e -> runBenchTcpProbe(false));

        JButton btnTcpDiscovery = new JButton("3. Đo TCP Discovery (Kết nối mới)");
        btnTcpDiscovery.addActionListener(e -> runBenchTcpProbe(true));

        JButton btnUdpRegDisc = new JButton("4. Đo UDP Registry Discovery");
        btnUdpRegDisc.addActionListener(e -> runBenchUdpRegDiscovery());

        JButton btnBcastExp = new JButton("5. Thử nghiệm Broadcast vs Unicast (Tailscale)");
        btnBcastExp.addActionListener(e -> runBenchTailscaleBroadcast());

        JButton btnBadMagic = new JButton("6. Gửi gói sai header 'XXXX'");
        btnBadMagic.addActionListener(e -> runBenchInvalidMagic());

        JButton btnScaling = new JButton("7. Bảng chi phí N máy");
        btnScaling.addActionListener(e -> appendBenchOutput(BenchmarkService.buildScalingComparisonTable() + "\n"));

        JButton btnOpenLogs = new JButton("Mở thư mục logs/");
        btnOpenLogs.addActionListener(e -> openDirectory(new File("logs")));

        buttons.add(btnUdpProbe);
        buttons.add(btnTcpKeepAlive);
        buttons.add(btnTcpDiscovery);
        buttons.add(btnUdpRegDisc);
        buttons.add(btnBcastExp);
        buttons.add(btnBadMagic);
        buttons.add(btnScaling);
        buttons.add(btnOpenLogs);

        JLabel lblNote = new JLabel(
                "Lưu ý đo Yêu cầu 2 (10% mất gói): TẮT giả lập mất gói trong app, dùng clumsy ở tầng mạng với bộ lọc: "
                        + "tcp.DstPort == 6070 or tcp.SrcPort == 6070 or udp.DstPort == 6071 or udp.SrcPort == 6071");
        lblNote.setForeground(new Color(140, 40, 0));
        lblNote.setFont(new Font("SansSerif", Font.BOLD, 12));

        lblBenchProgress = new JLabel("Trạng thái đo: Sẵn sàng.");

        JPanel noteAndProgress = new JPanel(new BorderLayout(4, 2));
        noteAndProgress.add(lblNote, BorderLayout.NORTH);
        noteAndProgress.add(lblBenchProgress, BorderLayout.SOUTH);

        top.add(params, BorderLayout.NORTH);
        top.add(buttons, BorderLayout.CENTER);
        top.add(noteAndProgress, BorderLayout.SOUTH);

        txtBenchOutput = new JTextArea();
        txtBenchOutput.setEditable(false);
        txtBenchOutput.setFont(new Font("Monospaced", Font.PLAIN, 12));

        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(txtBenchOutput), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildLogTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        txtLogArea = new JTextArea();
        txtLogArea.setEditable(false);
        txtLogArea.setFont(new Font("Monospaced", Font.PLAIN, 12));

        JPanel top = new JPanel(new BorderLayout());
        top.add(new JLabel("Tệp nhật ký đang ghi: " + logger.getLogFile().getAbsolutePath()), BorderLayout.WEST);
        JButton btnClear = new JButton("Xóa hiển thị");
        btnClear.addActionListener(e -> txtLogArea.setText(""));
        top.add(btnClear, BorderLayout.EAST);

        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(txtLogArea), BorderLayout.CENTER);
        return panel;
    }

    private void wireCallbacks() {
        logger.addListener(line -> SwingUtilities.invokeLater(() -> {
            if (txtLogArea != null) {
                txtLogArea.append(line + "\n");
                txtLogArea.setCaretPosition(txtLogArea.getDocument().getLength());
            }
        }));

        discoveryService.setListener(new PeerDiscoveryService.PeerListListener() {
            @Override
            public void onPeerListChanged(List<PeerInfo> peers) {
                currentPeers = peers;
                SwingUtilities.invokeLater(() -> updatePeerListsUi(peers));
            }

            @Override
            public void onStatsChanged(long udpSent, long udpRecv, long invalidMagic, long simDropped) {
                lastUdpSent = udpSent;
                lastUdpRecv = udpRecv;
                lastUdpInvalid = invalidMagic;
                lastSimDrop = simDropped;
                SwingUtilities.invokeLater(PeerChatFrame.this::refreshStatusBar);
            }
        });

        tcpService.setListener(new TcpPeerService.TcpEventListener() {
            @Override
            public void onChatMessageReceived(ChatMessage message) {
                addMessageToConversation(message);
                SwingUtilities.invokeLater(PeerChatFrame.this::refreshChatDisplay);
            }

            @Override
            public void onFileTransferUpdated(FileTransferStatus status) {
                SwingUtilities.invokeLater(() -> updateFileTransferUi(status));
            }

            @Override
            public void onTcpStatsChanged(long tcpInvalidMagicCount) {
                lastTcpInvalid = tcpInvalidMagicCount;
                SwingUtilities.invokeLater(PeerChatFrame.this::refreshStatusBar);
            }
        });
    }

    private void startNetworkServices() {
        try {
            tcpService.start();
        } catch (IOException e) {
            logger.error("STARTUP", "Không mở được cổng TCP " + tcpPort + ": " + e.getMessage());
            JOptionPane.showMessageDialog(this,
                    "Không mở được cổng TCP " + tcpPort + ": " + e.getMessage(),
                    "Lỗi cổng TCP", JOptionPane.ERROR_MESSAGE);
        }

        try {
            discoveryService.start();
        } catch (SocketException e) {
            logger.error("STARTUP", "Không mở được cổng UDP " + udpPort + ": " + e.getMessage());
            JOptionPane.showMessageDialog(this,
                    "Không mở được cổng UDP " + udpPort + ": " + e.getMessage(),
                    "Lỗi cổng UDP", JOptionPane.ERROR_MESSAGE);
        }
        refreshStatusBar();
    }

    private void applyIdentityConfig() {
        String newName = txtDisplayName.getText().trim();
        if (newName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Tên hiển thị không được để trống.");
            return;
        }
        String selectedIp = (String) cboLocalIp.getSelectedItem();
        if (selectedIp != null) {
            String ipOnly = selectedIp.split(" ")[0].trim();
            discoveryService.setAdvertisedIp(ipOnly);
        }
        discoveryService.setLocalDisplayName(newName);
        tcpService.setLocalDisplayName(newName);
        discoveryService.triggerImmediateDiscovery();
        logger.info("CONFIG", "Cập nhật định danh cục bộ: " + newName + " / IP=" + cboLocalIp.getSelectedItem());
    }

    private void applyRegistryConfig() {
        String host = txtRegistryHost.getText().trim();
        int port = parseIntSafe(txtRegistryPort.getText().trim(), ProtocolConstants.DEFAULT_UDP_PORT);
        discoveryService.setRegistryConfig(host, port);
        discoveryService.triggerImmediateDiscovery();
        logger.info("CONFIG", host.isEmpty()
                ? "Đã tắt chế độ UDP Registry client."
                : "Đã cấu hình UDP Registry Server: " + host + ":" + port);
    }

    private void applySimulatedLoss() {
        double pct = parseDoubleSafe(txtSimLossPct.getText().trim(), ProtocolConstants.DEFAULT_SIMULATED_LOSS_PERCENT);
        discoveryService.setSimulatedLoss(chkSimLoss.isSelected(), pct);
        refreshStatusBar();
    }

    private void updatePeerListsUi(List<PeerInfo> peers) {
        long now = System.currentTimeMillis();
        String prevSelected = selectedConversationKey;

        peerListModel.clear();
        peerListModel.addElement(new ConversationEntry(
                GROUP_KEY, "[# NHÓM CHUNG - " + peers.size() + " thành viên online]", null));

        int selectIdx = 0;
        for (int i = 0; i < peers.size(); i++) {
            PeerInfo p = peers.get(i);
            long idleSec = p.getIdleSeconds(now);
            String label = String.format("%s (%s:%d) [%s | %ds]",
                    p.getDisplayName(), p.getIpAddress(), p.getTcpPort(), p.getDiscoverySource(), idleSec);
            peerListModel.addElement(new ConversationEntry(p.getPeerId(), label, p));
            if (p.getPeerId().equals(prevSelected)) {
                selectIdx = i + 1;
            }
        }
        lstPeers.setSelectedIndex(selectIdx);

        // Cập nhật combo chọn thành viên gửi tệp
        PeerInfo selectedFilePeer = (PeerInfo) cboFilePeer.getSelectedItem();
        cboFilePeer.removeAllItems();
        for (PeerInfo p : peers) {
            cboFilePeer.addItem(p);
            if (selectedFilePeer != null && p.getPeerId().equals(selectedFilePeer.getPeerId())) {
                cboFilePeer.setSelectedItem(p);
            }
        }
        refreshStatusBar();
    }

    private void refreshChatDisplay() {
        String key = selectedConversationKey;
        if (GROUP_KEY.equals(key)) {
            lblChatTarget.setText("Đang chọn: [# NHÓM CHUNG - Chat nhóm qua TCP tới tất cả thành viên]");
        } else {
            PeerInfo p = discoveryService.findPeerById(key);
            if (p != null) {
                lblChatTarget.setText("Chat 1-1 qua TCP với: " + p.getDisplayName()
                        + " (" + p.getIpAddress() + ":" + p.getTcpPort() + ")");
            } else {
                lblChatTarget.setText("Chat 1-1 (Thành viên hiện đã offline)");
            }
        }

        List<ChatMessage> msgs = conversations.getOrDefault(key, new ArrayList<>());
        StringBuilder sb = new StringBuilder();
        for (ChatMessage m : msgs) {
            sb.append(m.formatForDisplay()).append('\n');
        }
        txtChatArea.setText(sb.toString());
        txtChatArea.setCaretPosition(txtChatArea.getDocument().getLength());
    }

    private void sendCurrentChatMessage() {
        String text = txtMessageInput.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        txtMessageInput.setText("");
        String key = selectedConversationKey;

        if (GROUP_KEY.equals(key)) {
            List<PeerInfo> targets = discoveryService.getPeersSnapshot();
            if (targets.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Chưa có thành viên nào online trong danh sách để gửi chat nhóm.");
                return;
            }
            uiWorkers.execute(() -> {
                ChatMessage[] localHolder = new ChatMessage[1];
                int ok = tcpService.sendGroupMessage(targets, text, localHolder);
                if (localHolder[0] != null) {
                    addMessageToConversation(localHolder[0]);
                }
                SwingUtilities.invokeLater(() -> {
                    refreshChatDisplay();
                    if (ok == 0) {
                        JOptionPane.showMessageDialog(this, "Không gửi được tới thành viên nào qua TCP.");
                    }
                });
            });
        } else {
            PeerInfo target = discoveryService.findPeerById(key);
            if (target == null) {
                JOptionPane.showMessageDialog(this, "Thành viên này hiện không còn trực tuyến.");
                return;
            }
            uiWorkers.execute(() -> {
                try {
                    ChatMessage sent = tcpService.sendDirectMessage(target, text);
                    addMessageToConversation(sent);
                    SwingUtilities.invokeLater(this::refreshChatDisplay);
                } catch (IOException ex) {
                    logger.error("TCP-CHAT", "Gửi tin nhắn thất bại: " + ex.getMessage());
                    SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                            this, "Không gửi được tin nhắn TCP tới " + target.getDisplayName()
                                    + ": " + ex.getMessage(), "Lỗi TCP", JOptionPane.ERROR_MESSAGE));
                }
            });
        }
    }

    private void quickSendFileFromChat() {
        PeerInfo target = null;
        if (!GROUP_KEY.equals(selectedConversationKey)) {
            target = discoveryService.findPeerById(selectedConversationKey);
        }
        if (target == null) {
            List<PeerInfo> peers = discoveryService.getPeersSnapshot();
            if (peers.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Chưa có thành viên nào trực tuyến để gửi tệp.");
                return;
            }
            target = (PeerInfo) JOptionPane.showInputDialog(this, "Chọn thành viên nhận tệp:",
                    "Gửi tệp qua TCP (SHA-256)", JOptionPane.QUESTION_MESSAGE,
                    null, peers.toArray(new PeerInfo[0]), peers.get(0));
            if (target == null) {
                return;
            }
        }
        JFileChooser fc = new JFileChooser();
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File f = fc.getSelectedFile();
            launchFileSend(target, f);
        }
    }

    private void chooseFileToSend() {
        JFileChooser fc = new JFileChooser();
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            selectedFileToSend = fc.getSelectedFile();
            txtSelectedFile.setText(selectedFileToSend.getAbsolutePath());
        }
    }

    private void startFileSendFromTab() {
        PeerInfo target = (PeerInfo) cboFilePeer.getSelectedItem();
        if (target == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn thành viên nhận tệp.");
            return;
        }
        if (selectedFileToSend == null || !selectedFileToSend.isFile()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một tệp hợp lệ để gửi.");
            return;
        }
        launchFileSend(target, selectedFileToSend);
    }

    private void launchFileSend(PeerInfo target, File file) {
        uiWorkers.execute(() -> {
            try {
                tcpService.sendFile(target, file);
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                        this, "Lỗi gửi tệp: " + ex.getMessage(), "Lỗi truyền tệp", JOptionPane.ERROR_MESSAGE));
            }
        });
    }

    private void chooseDownloadDir() {
        JFileChooser fc = new JFileChooser(tcpService.getDownloadDirectory());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            tcpService.setDownloadDirectory(fc.getSelectedFile());
            lblDownloadDir.setText(tcpService.getDownloadDirectory().getAbsolutePath());
        }
    }

    private void updateFileTransferUi(FileTransferStatus status) {
        fileTransfers.put(status.getTransferId(), status);

        progressFile.setValue(status.getPercent());
        progressFile.setString(String.format(Locale.US, "%s '%s': %d%% (%.2f MB/s) - %s",
                status.getDirection(), status.getFileName(), status.getPercent(),
                status.getSpeedMBps(), status.getState()));

        String hashInfo = "SHA-256 nguồn: " + shortenHash(status.getExpectedSha256())
                + " | SHA-256 đích: " + shortenHash(status.getActualSha256());
        if (!status.getSavedPath().isEmpty()) {
            hashInfo += " | Lưu: " + status.getSavedPath();
        }
        lblFileDetail.setText(hashInfo);

        fileTableModel.setRowCount(0);
        for (FileTransferStatus s : fileTransfers.values()) {
            fileTableModel.addRow(new Object[]{
                    s.getTransferId(),
                    s.getDirection(),
                    s.getPeerLabel(),
                    s.getFileName(),
                    formatBytes(s.getTotalBytes()),
                    s.getPercent() + "%",
                    String.format(Locale.US, "%.2f MB/s", s.getSpeedMBps()),
                    s.getState() + " [" + shortenHash(s.getExpectedSha256()) + "]"
            });
        }
    }

    private void rescanNetworkInterfaces() {
        try {
            List<NetworkInterfaceInfo> list = NetworkInterfaceScanner.scanAll();
            fillNetworkTable(list);
            String preferred = NetworkInterfaceScanner.choosePreferredLocalIp(list);
            populateLocalIpCombo(list, preferred);
            lblNetSummary.setText("Đã quét " + list.size() + " địa chỉ IP. IP ưu tiên đề xuất: " + preferred);
            logger.info("NET-SCAN", "Đã làm mới danh sách NetworkInterface (" + list.size() + " mục).");
        } catch (SocketException ex) {
            JOptionPane.showMessageDialog(this, "Lỗi quét giao diện mạng: " + ex.getMessage());
        }
    }

    private void fillNetworkTable(List<NetworkInterfaceInfo> list) {
        netTableModel.setRowCount(0);
        for (NetworkInterfaceInfo info : list) {
            netTableModel.addRow(new Object[]{
                    info.getInterfaceName(),
                    info.getDisplayName(),
                    info.isUp() ? "UP" : "DOWN",
                    info.getIpVersion(),
                    info.getIpAddress(),
                    "/" + info.getPrefixLength(),
                    info.getBroadcastAddress(),
                    info.getClassification()
            });
        }
    }

    private void populateLocalIpCombo(List<NetworkInterfaceInfo> list, String preferredIp) {
        cboLocalIp.removeAllItems();
        int selectedIndex = 0;
        int idx = 0;
        for (NetworkInterfaceInfo info : list) {
            if (info.isUp() && info.isIpv4()) {
                String item = info.getIpAddress() + " (" + info.getClassification() + ")";
                cboLocalIp.addItem(item);
                if (info.getIpAddress().equals(preferredIp)) {
                    selectedIndex = idx;
                }
                idx++;
            }
        }
        if (cboLocalIp.getItemCount() == 0) {
            cboLocalIp.addItem("127.0.0.1 (Loopback)");
        }
        cboLocalIp.setSelectedIndex(selectedIndex);
    }

    private void fillBenchmarkHostFromSelectedPeer() {
        ConversationEntry sel = lstPeers.getSelectedValue();
        if (sel != null && sel.peer != null) {
            txtBenchHost.setText(sel.peer.getIpAddress());
            txtBenchTcpPort.setText(String.valueOf(sel.peer.getTcpPort()));
            return;
        }
        List<PeerInfo> peers = discoveryService.getPeersSnapshot();
        if (!peers.isEmpty()) {
            txtBenchHost.setText(peers.get(0).getIpAddress());
            txtBenchTcpPort.setText(String.valueOf(peers.get(0).getTcpPort()));
        } else {
            JOptionPane.showMessageDialog(this, "Chưa có thành viên nào trong danh sách.");
        }
    }

    private void runBenchUdpProbe() {
        String host = txtBenchHost.getText().trim();
        int port = parseIntSafe(txtBenchUdpPort.getText().trim(), ProtocolConstants.DEFAULT_UDP_PORT);
        int count = Math.max(1, parseIntSafe(txtBenchCount.getText().trim(), 100));
        String tag = txtBenchCondition.getText().trim();

        uiWorkers.execute(() -> {
            try {
                BenchmarkService.BenchmarkSummary sum = benchmarkService.runUdpProbe(
                        host, port, count, 1_500, tag,
                        p -> SwingUtilities.invokeLater(() -> lblBenchProgress.setText(p)));
                appendBenchOutput(sum.reportText + "\n");
                SwingUtilities.invokeLater(() -> lblBenchProgress.setText("Hoàn tất đo UDP Probe."));
            } catch (IOException ex) {
                appendBenchOutput("Lỗi đo UDP Probe: " + ex.getMessage() + "\n");
            }
        });
    }

    private void runBenchTcpProbe(boolean newConnectionPerProbe) {
        String host = txtBenchHost.getText().trim();
        int port = parseIntSafe(txtBenchTcpPort.getText().trim(), ProtocolConstants.DEFAULT_TCP_PORT);
        int count = Math.max(1, parseIntSafe(txtBenchCount.getText().trim(), 100));
        String tag = txtBenchCondition.getText().trim();

        uiWorkers.execute(() -> {
            try {
                BenchmarkService.BenchmarkSummary sum = benchmarkService.runTcpProbe(
                        host, port, count, 3_000, newConnectionPerProbe, tag,
                        p -> SwingUtilities.invokeLater(() -> lblBenchProgress.setText(p)));
                appendBenchOutput(sum.reportText + "\n");
                SwingUtilities.invokeLater(() -> lblBenchProgress.setText("Hoàn tất đo TCP."));
            } catch (IOException ex) {
                appendBenchOutput("Lỗi đo TCP: " + ex.getMessage() + "\n");
            }
        });
    }

    private void runBenchUdpRegDiscovery() {
        String host = txtBenchHost.getText().trim();
        int port = parseIntSafe(txtBenchUdpPort.getText().trim(), ProtocolConstants.DEFAULT_UDP_PORT);
        int count = Math.max(1, parseIntSafe(txtBenchCount.getText().trim(), 20));
        String tag = txtBenchCondition.getText().trim();

        uiWorkers.execute(() -> {
            try {
                BenchmarkService.BenchmarkSummary sum = benchmarkService.runUdpRegistryDiscoveryBenchmark(
                        host, port, count, 1_500, tag,
                        p -> SwingUtilities.invokeLater(() -> lblBenchProgress.setText(p)));
                appendBenchOutput(sum.reportText + "\n");
                SwingUtilities.invokeLater(() -> lblBenchProgress.setText("Hoàn tất đo UDP Registry Discovery."));
            } catch (IOException ex) {
                appendBenchOutput("Lỗi đo UDP Registry Discovery: " + ex.getMessage() + "\n");
            }
        });
    }

    private void runBenchTailscaleBroadcast() {
        String host = txtBenchHost.getText().trim();
        int port = parseIntSafe(txtBenchUdpPort.getText().trim(), ProtocolConstants.DEFAULT_UDP_PORT);
        int count = Math.max(1, Math.min(100, parseIntSafe(txtBenchCount.getText().trim(), 20)));

        uiWorkers.execute(() -> {
            try {
                String report = benchmarkService.runTailscaleBroadcastExperiment(
                        host, port, count, 800,
                        p -> SwingUtilities.invokeLater(() -> lblBenchProgress.setText(p)));
                appendBenchOutput(report + "\n");
                SwingUtilities.invokeLater(() -> lblBenchProgress.setText("Hoàn tất thử nghiệm Broadcast vs Unicast."));
            } catch (IOException ex) {
                appendBenchOutput("Lỗi thử nghiệm Broadcast: " + ex.getMessage() + "\n");
            }
        });
    }

    private void runBenchInvalidMagic() {
        String host = txtBenchHost.getText().trim();
        int tPort = parseIntSafe(txtBenchTcpPort.getText().trim(), ProtocolConstants.DEFAULT_TCP_PORT);
        int uPort = parseIntSafe(txtBenchUdpPort.getText().trim(), ProtocolConstants.DEFAULT_UDP_PORT);

        uiWorkers.execute(() -> {
            String report = benchmarkService.sendInvalidMagicTest(host, tPort, uPort);
            appendBenchOutput(report + "\n");
        });
    }

    private void appendBenchOutput(String text) {
        SwingUtilities.invokeLater(() -> {
            txtBenchOutput.append(text);
            txtBenchOutput.setCaretPosition(txtBenchOutput.getDocument().getLength());
        });
    }

    private void addMessageToConversation(ChatMessage msg) {
        conversations.computeIfAbsent(msg.getConversationKey(), k -> new ArrayList<>()).add(msg);
    }

    private void refreshStatusBar() {
        String lossStr = discoveryService.isSimulatedLossEnabled()
                ? String.format(Locale.US, "BẬT (%.0f%% - đã bỏ %d)",
                discoveryService.getSimulatedLossPercent(), lastSimDrop)
                : "TẮT";
        lblStatusBar.setText(String.format(
                "PeerID: %s | TCP: %d | UDP: %d | Header: %s | Thành viên online: %d | "
                        + "UDP gửi/nhận: %d/%d | Sai header bị chặn (UDP/TCP): %d/%d | Giả lập mất gói UDP: %s",
                localPeerId, tcpPort, udpPort, ProtocolConstants.MAGIC_STRING, currentPeers.size(),
                lastUdpSent, lastUdpRecv, lastUdpInvalid, lastTcpInvalid, lossStr));
    }

    private void openDirectory(File dir) {
        if (!dir.exists()) {
            dir.mkdirs();
        }
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Đường dẫn: " + dir.getAbsolutePath());
        }
    }

    private void shutdownAndExit() {
        discoveryService.stop();
        tcpService.stop();
        uiWorkers.shutdownNow();
        dispose();
        System.exit(0);
    }

    private static String resolveDefaultHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "Peer-Nhom07";
        }
    }

    private static int parseIntSafe(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDoubleSafe(String s, double fallback) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String shortenHash(String hex) {
        if (hex == null || hex.isEmpty()) {
            return "-";
        }
        return hex.length() > 16 ? hex.substring(0, 16) + "..." : hex;
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        return String.format(Locale.US, "%.2f MB", mb);
    }
}
