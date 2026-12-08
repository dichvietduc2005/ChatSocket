package com.chat.client;

import com.chat.client.network.HttpUploadClient;
import com.chat.client.network.MulticastAdminListener;
import com.chat.client.ui.ChatMessageCell;
import com.chat.client.ui.ChatStyles;
import com.chat.client.ui.ConversationItem;
import com.chat.client.ui.ConversationItem.Kind;
import com.chat.client.ui.ConversationListCell;
import com.chat.client.ui.LoginDialog;
import com.chat.common.crypto.SSLUtil;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import javax.net.ssl.SSLSocket;
import java.awt.Toolkit;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

public class ClientMain extends Application {
    private static final String ROOM_KEY = "__ROOM__";
    private static final String ADMIN_KEY = "__ADMIN__";

    private static final PseudoClass PC_CONNECTED = PseudoClass.getPseudoClass("connected");
    private static final PseudoClass PC_CONNECTING = PseudoClass.getPseudoClass("connecting");
    private static final PseudoClass PC_DISCONNECTED = PseudoClass.getPseudoClass("disconnected");

    // --- UI COMPONENTS ---
    private Stage mainStage;
    private ListView<ChatMessage> chatWindow;
    private ListView<ConversationItem> conversationList;
    private TextField searchField;
    private TextField inputField;
    private Button sendBtn;
    private Button fileBtn;
    private Button buzzBtn;
    private Button joinRoomBtn;
    private Button leaveRoomBtn;
    private Label roomPillLabel;
    private Label statusPill;
    private Label headerTitleLabel;
    private Label headerSubtitleLabel;
    private HBox emergencyBanner;
    private Label emergencyLabel;

    // --- DATA ---
    private final Map<String, ObservableList<ChatMessage>> conversations = new HashMap<>();
    private final ObservableList<ConversationItem> sidebarItems = FXCollections.observableArrayList();
    private final Map<String, Integer> unreadCounts = new HashMap<>();
    private final Set<String> currentOnlineSet = new LinkedHashSet<>();
    private final Set<String> knownUsers = new LinkedHashSet<>();
    private final Map<String, String> userIpMap = new HashMap<>();

    private String currentKey = ROOM_KEY;
    private boolean updatingSidebar;
    private String currentRoom = NetworkConstants.DEFAULT_ROOM;
    private String serverHost = NetworkConstants.DEFAULT_CLIENT_HOST;
    private int serverPort = NetworkConstants.TCP_SSL_PORT;
    private String uploadApiUrl;

    // --- NETWORK ---
    private volatile SSLSocket sslSocket;
    private volatile boolean connectionClosed;
    private volatile ObjectOutputStream out;
    private ObjectInputStream in;
    private final ReentrantLock writeLock = new ReentrantLock();
    private String username;
    private String userEmail = "";

    // --- BUZZ & MULTICAST ---
    private volatile DatagramSocket buzzSocket;
    private final MulticastAdminListener adminListener = new MulticastAdminListener();

    @Override
    public void start(Stage primaryStage) {
        this.mainStage = primaryStage;
        loadRuntimeConfig();

        var loginResult = LoginDialog.showAndWait(serverHost, serverPort);
        if (loginResult.isEmpty()) {
            return;
        }
        var credentials = loginResult.get();
        username = credentials.username();
        userEmail = credentials.email();
        serverHost = credentials.host();
        serverPort = credentials.port();
        if (uploadApiUrl == null || uploadApiUrl.isBlank()) {
            uploadApiUrl = "http://" + serverHost + ":" + NetworkConstants.HTTP_FILE_PORT + "/upload";
        }

        conversations.put(ROOM_KEY, FXCollections.observableArrayList());
        conversations.put(ADMIN_KEY, FXCollections.observableArrayList());

        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");

        root.setLeft(buildSidebar());
        root.setCenter(buildMainChatPane(primaryStage));

        rebuildSidebarItems();
        ConversationItem initialItem = conversationList.getSelectionModel().getSelectedItem();
        if (initialItem != null) {
            onConversationSelected(initialItem);
        }

        Scene scene = new Scene(root, 960, 640);
        ChatStyles.apply(scene);

        primaryStage.setMinWidth(740);
        primaryStage.setMinHeight(500);
        primaryStage.setTitle("ChatSocket — " + username);
        primaryStage.setScene(scene);
        primaryStage.setOnHidden(e -> closeConnection());
        primaryStage.show();

        Thread.ofVirtual().name("chat-client-connect").start(this::connectToServer);

        try {
            adminListener.start(Platform::runLater, message -> {
                addMessageToConversation(ADMIN_KEY, message);
                emergencyLabel.setText("KHẨN CẤP (Admin): " + message.getContent());
                emergencyBanner.setVisible(true);
            });
        } catch (IOException e) {
            System.err.println("Failed to start Multicast Admin Listener: " + e.getMessage());
        }
    }

    private VBox buildSidebar() {
        VBox sidebar = new VBox();
        sidebar.setPrefWidth(260);
        sidebar.setMinWidth(220);
        sidebar.getStyleClass().add("sidebar");

        VBox topBox = new VBox(8);
        topBox.getStyleClass().add("sidebar-top");

        HBox brandRow = new HBox(8);
        brandRow.setAlignment(Pos.CENTER_LEFT);
        Label brandLabel = new Label("ChatSocket");
        brandLabel.getStyleClass().add("sidebar-brand");
        Region brandSpacer = new Region();
        HBox.setHgrow(brandSpacer, Priority.ALWAYS);
        Label userChip = new Label(username);
        userChip.getStyleClass().add("sidebar-user");
        brandRow.getChildren().addAll(brandLabel, brandSpacer, userChip);

        searchField = new TextField();
        searchField.setPromptText("Tìm thành viên...");
        searchField.getStyleClass().add("sidebar-search");

        topBox.getChildren().addAll(brandRow, searchField);

        // Room quick bar
        HBox roomBar = new HBox(8);
        roomBar.setAlignment(Pos.CENTER_LEFT);
        roomBar.getStyleClass().add("room-bar");
        roomPillLabel = new Label("#" + currentRoom);
        roomPillLabel.getStyleClass().add("room-pill");
        Region roomSpacer = new Region();
        HBox.setHgrow(roomSpacer, Priority.ALWAYS);

        joinRoomBtn = new Button("+ Phòng");
        joinRoomBtn.getStyleClass().add("subtle-btn");
        joinRoomBtn.setTooltip(new Tooltip("Tạo hoặc tham gia phòng chat (JOIN <tên_phòng>)"));
        joinRoomBtn.setOnAction(e -> promptAndJoinRoom());

        roomBar.getChildren().addAll(roomPillLabel, roomSpacer, joinRoomBtn);

        Label sectionLabel = new Label("KÊNH & THÀNH VIÊN");
        sectionLabel.getStyleClass().add("section-label");

        FilteredList<ConversationItem> filteredItems = new FilteredList<>(sidebarItems, item -> true);
        searchField.textProperty().addListener((obs, oldVal, query) -> {
            String q = query == null ? "" : query.trim().toLowerCase();
            filteredItems.setPredicate(item -> {
                if (q.isEmpty() || item.kind() != Kind.USER) {
                    return true;
                }
                return item.displayName().toLowerCase().contains(q);
            });
        });

        conversationList = new ListView<>(filteredItems);
        conversationList.getStyleClass().add("conversation-list");
        conversationList.setCellFactory(list -> new ConversationListCell());
        VBox.setVgrow(conversationList, Priority.ALWAYS);

        conversationList.getSelectionModel().selectedItemProperty().addListener((obs, oldItem, selected) -> {
            if (!updatingSidebar && selected != null) {
                onConversationSelected(selected);
            }
        });

        sidebar.getChildren().addAll(topBox, roomBar, sectionLabel, conversationList);
        return sidebar;
    }

    private BorderPane buildMainChatPane(Stage stage) {
        BorderPane pane = new BorderPane();

        // Top: Header + Emergency Banner
        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("app-header");

        VBox headerInfo = new VBox(2);
        headerTitleLabel = new Label("#" + currentRoom);
        headerTitleLabel.getStyleClass().add("header-title");
        headerSubtitleLabel = new Label("Kênh chat nhóm trong phòng hiện tại");
        headerSubtitleLabel.getStyleClass().add("header-subtitle");
        headerInfo.getChildren().addAll(headerTitleLabel, headerSubtitleLabel);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        leaveRoomBtn = new Button("Rời phòng");
        leaveRoomBtn.getStyleClass().add("secondary-btn");
        leaveRoomBtn.managedProperty().bind(leaveRoomBtn.visibleProperty());
        leaveRoomBtn.setVisible(false);
        leaveRoomBtn.setOnAction(e -> sendLeaveRoom());

        statusPill = new Label("Đang kết nối TLS...");
        statusPill.getStyleClass().add("status-pill");
        setStatusState(PC_CONNECTING, "Đang kết nối TLS...");

        header.getChildren().addAll(headerInfo, spacer, leaveRoomBtn, statusPill);

        emergencyBanner = new HBox(10);
        emergencyBanner.setAlignment(Pos.CENTER_LEFT);
        emergencyBanner.getStyleClass().add("emergency-banner");
        emergencyBanner.managedProperty().bind(emergencyBanner.visibleProperty());
        emergencyBanner.setVisible(false);

        emergencyLabel = new Label();
        emergencyLabel.setId("admin-emergency");
        emergencyLabel.getStyleClass().add("emergency-label");
        emergencyLabel.setWrapText(true);
        HBox.setHgrow(emergencyLabel, Priority.ALWAYS);

        Button dismissBanner = new Button("✕");
        dismissBanner.getStyleClass().add("subtle-btn");
        dismissBanner.setOnAction(e -> emergencyBanner.setVisible(false));
        emergencyBanner.getChildren().addAll(emergencyLabel, dismissBanner);

        pane.setTop(new VBox(header, emergencyBanner));

        // Center: Message ListView with empty placeholder
        VBox emptyState = new VBox(6);
        emptyState.setAlignment(Pos.CENTER);
        Label emptyTitle = new Label("Chưa có tin nhắn nào");
        emptyTitle.getStyleClass().add("empty-state-title");
        Label emptySub = new Label("Hãy gửi tin nhắn đầu tiên hoặc dùng /join <phòng> để đổi phòng.");
        emptySub.getStyleClass().add("empty-state-subtitle");
        emptyState.getChildren().addAll(emptyTitle, emptySub);

        chatWindow = new ListView<>();
        chatWindow.getStyleClass().add("chat-list");
        chatWindow.setPlaceholder(emptyState);
        chatWindow.setCellFactory(list -> new ChatMessageCell(
                username,
                this::showEnlargedImage,
                url -> getHostServices().showDocument(url)
        ));
        chatWindow.setItems(conversations.get(ROOM_KEY));
        pane.setCenter(chatWindow);

        // Bottom: Composer bar
        HBox composer = new HBox(8);
        composer.setAlignment(Pos.CENTER);
        composer.getStyleClass().add("composer-bar");

        fileBtn = new Button("Tệp");
        fileBtn.getStyleClass().add("icon-btn");
        fileBtn.setTooltip(new Tooltip("Gửi tệp hoặc hình ảnh qua HTTP"));
        fileBtn.setOnAction(e -> selectAndUploadFile(stage));

        buzzBtn = new Button("BUZZ");
        buzzBtn.getStyleClass().add("buzz-btn");
        buzzBtn.setTooltip(new Tooltip("Rung cửa sổ người đang chat riêng (UDP Unicast)"));
        buzzBtn.setDisable(true);
        buzzBtn.setOnAction(e -> sendBuzz());

        inputField = new TextField();
        inputField.setPromptText("Nhập tin nhắn vào #" + currentRoom + "...");
        inputField.getStyleClass().add("composer-input");
        HBox.setHgrow(inputField, Priority.ALWAYS);
        inputField.setOnAction(e -> sendMessage());

        sendBtn = new Button("Gửi");
        sendBtn.getStyleClass().add("composer-send-btn");
        sendBtn.setDisable(true);
        sendBtn.setOnAction(e -> sendMessage());

        inputField.textProperty().addListener((o, a, b) -> updateComposerState());

        composer.getChildren().addAll(fileBtn, buzzBtn, inputField, sendBtn);
        pane.setBottom(composer);

        return pane;
    }

    private void onConversationSelected(ConversationItem item) {
        if (item.kind() == Kind.USER && item.self()) {
            Platform.runLater(this::restoreSidebarSelection);
            return;
        }
        currentKey = item.key();
        int previousUnread = unreadCounts.getOrDefault(currentKey, 0);
        unreadCounts.put(currentKey, 0);
        if (previousUnread > 0) {
            Platform.runLater(this::rebuildSidebarItems);
        }

        switch (item.kind()) {
            case ROOM -> {
                headerTitleLabel.setText("#" + currentRoom);
                headerSubtitleLabel.setText("Phòng chat nhóm • Hỗ trợ /join <phòng> và /leave");
            }
            case ADMIN -> {
                headerTitleLabel.setText("Thông báo Admin (Multicast)");
                headerSubtitleLabel.setText("Kênh thông báo khẩn cấp đã xác thực Ed25519 (chỉ đọc)");
            }
            case USER -> {
                headerTitleLabel.setText(item.displayName());
                headerSubtitleLabel.setText(item.online()
                        ? "Đang trực tuyến • Nhắn tin riêng 1-1"
                        : "Đang ngoại tuyến • Tin nhắn sẽ chuyển qua Email nếu có");
            }
        }

        switchChatData(currentKey);
        updateComposerState();
    }

    private void updateComposerState() {
        boolean isAdminChannel = ADMIN_KEY.equals(currentKey);
        boolean isDirectUser = !ROOM_KEY.equals(currentKey) && !ADMIN_KEY.equals(currentKey);

        inputField.setDisable(isAdminChannel);
        fileBtn.setDisable(isAdminChannel);
        buzzBtn.setDisable(!isDirectUser || !currentOnlineSet.contains(currentKey));

        if (isAdminChannel) {
            inputField.setPromptText("Kênh thông báo quản trị (chỉ đọc)");
            sendBtn.setDisable(true);
        } else if (isDirectUser) {
            inputField.setPromptText("Nhắn tin riêng cho " + currentKey + "...");
            sendBtn.setDisable(inputField.getText().trim().isEmpty());
        } else {
            inputField.setPromptText("Nhập tin nhắn vào #" + currentRoom + "...");
            sendBtn.setDisable(inputField.getText().trim().isEmpty());
        }
    }

    private void switchChatData(String key) {
        if (chatWindow == null) {
            return;
        }
        ObservableList<ChatMessage> list = conversations.computeIfAbsent(key, k -> FXCollections.observableArrayList());
        chatWindow.setItems(list);
        if (!list.isEmpty()) {
            chatWindow.scrollTo(list.size() - 1);
        }
    }

    private void setStatusState(PseudoClass activeState, String text) {
        statusPill.pseudoClassStateChanged(PC_CONNECTED, activeState == PC_CONNECTED);
        statusPill.pseudoClassStateChanged(PC_CONNECTING, activeState == PC_CONNECTING);
        statusPill.pseudoClassStateChanged(PC_DISCONNECTED, activeState == PC_DISCONNECTED);
        statusPill.setText(text);
    }

    // --- NETWORK LOGIC ---
    private void connectToServer() {
        try {
            var sslContext = SSLUtil.createPinnedClientSSLContext();
            synchronized (this) {
                if (connectionClosed) {
                    return;
                }
                sslSocket = (SSLSocket) sslContext.getSocketFactory().createSocket();
            }
            SSLUtil.connectAndHandshake(sslSocket, serverHost, serverPort);

            in = new ObjectInputStream(sslSocket.getInputStream());
            out = new ObjectOutputStream(sslSocket.getOutputStream());

            ChatMessage loginMsg = new ChatMessage(OpCode.LOGIN, username, null, null);
            loginMsg.setSenderEmail(userEmail);
            writePacket(loginMsg);
            sslSocket.setSoTimeout(0);

            Platform.runLater(() -> setStatusState(PC_CONNECTED, "TLS • " + serverHost + ":" + serverPort));
            initBuzzListener();

            while (sslSocket != null && !sslSocket.isClosed() && !connectionClosed) {
                try {
                    Object obj = in.readObject();
                    if (obj instanceof ChatMessage msg) {
                        handleIncomingMessage(msg);
                    }
                } catch (SocketException e) {
                    if (connectionClosed || (sslSocket != null && sslSocket.isClosed())) {
                        break;
                    }
                    throw e;
                } catch (EOFException e) {
                    Platform.runLater(() -> setStatusState(PC_DISCONNECTED, "Mất kết nối server"));
                    break;
                }
            }
        } catch (Exception e) {
            Platform.runLater(() -> {
                if (mainStage.isShowing()) {
                    setStatusState(PC_DISCONNECTED, "Kết nối TLS thất bại");
                    statusPill.setTooltip(new Tooltip(e.getMessage()));
                }
            });
        } finally {
            closeChatSocket();
            stopBuzzListener();
        }
    }

    private void handleIncomingMessage(ChatMessage msg) {
        OpCode op = msg.getOpCode();
        if (op == OpCode.USER_LIST) {
            updateUserList(msg.getContent());
            return;
        }
        Platform.runLater(() -> {
            switch (op) {
                case JOIN_ROOM -> {
                    String room = extractJoinedRoom(msg);
                    if (room != null && !room.isBlank()) {
                        applyCurrentRoom(room);
                    }
                    addMessageToConversation(ROOM_KEY, msg);
                }
                case LEAVE_ROOM -> {
                    String room = (msg.getReceiver() != null && !msg.getReceiver().isBlank())
                            ? msg.getReceiver().trim()
                            : NetworkConstants.DEFAULT_ROOM;
                    applyCurrentRoom(room);
                    addMessageToConversation(ROOM_KEY, msg);
                }
                case CHAT_GROUP, LEFT, ERROR -> addMessageToConversation(ROOM_KEY, msg);
                case CHAT_MSG -> {
                    String targetKey = Objects.equals(msg.getSender(), username)
                            ? msg.getReceiver()
                            : msg.getSender();
                    addMessageToConversation(targetKey, msg);
                }
                default -> {
                }
            }
        });
    }

    private void applyCurrentRoom(String room) {
        currentRoom = room;
        roomPillLabel.setText("#" + room);
        leaveRoomBtn.setVisible(!NetworkConstants.DEFAULT_ROOM.equals(room));
        if (ROOM_KEY.equals(currentKey)) {
            headerTitleLabel.setText("#" + room);
            updateComposerState();
        }
        rebuildSidebarItems();
    }

    private static String extractJoinedRoom(ChatMessage msg) {
        if (msg.getReceiver() != null && !msg.getReceiver().isBlank()) {
            return msg.getReceiver().trim();
        }
        String content = msg.getContent();
        if (content != null && content.startsWith("JOINED ")) {
            return content.substring(7).trim();
        }
        return null;
    }

    private void addMessageToConversation(String key, ChatMessage msg) {
        if (key == null || key.isBlank()) {
            return;
        }
        ObservableList<ChatMessage> list = conversations.computeIfAbsent(key, k -> FXCollections.observableArrayList());
        list.add(msg);

        if (Objects.equals(currentKey, key)) {
            if (!list.isEmpty()) {
                chatWindow.scrollTo(list.size() - 1);
            }
        } else {
            unreadCounts.merge(key, 1, Integer::sum);
            rebuildSidebarItems();
        }
    }

    private void updateUserList(String userStr) {
        if (userStr == null) {
            return;
        }
        Platform.runLater(() -> {
            currentOnlineSet.clear();
            userIpMap.clear();
            if (!userStr.isBlank()) {
                for (String u : userStr.split(",")) {
                    String entry = u.trim();
                    if (entry.isEmpty()) {
                        continue;
                    }
                    String[] parts = entry.split(":", 2);
                    String name = parts[0].trim();
                    if (!name.isEmpty()) {
                        String ip = parts.length > 1 ? parts[1].trim() : "127.0.0.1";
                        userIpMap.put(name, ip);
                        currentOnlineSet.add(name);
                        knownUsers.add(name);
                    }
                }
            }
            rebuildSidebarItems();
            updateComposerState();
        });
    }

    private void rebuildSidebarItems() {
        List<ConversationItem> next = new ArrayList<>();
        next.add(new ConversationItem(
                ROOM_KEY,
                Kind.ROOM,
                "#" + currentRoom,
                "Phòng chat nhóm",
                true,
                false,
                unreadCounts.getOrDefault(ROOM_KEY, 0)
        ));
        next.add(new ConversationItem(
                ADMIN_KEY,
                Kind.ADMIN,
                "Thông báo Admin",
                "Multicast khẩn cấp",
                true,
                false,
                unreadCounts.getOrDefault(ADMIN_KEY, 0)
        ));

        for (String user : knownUsers) {
            boolean isSelf = Objects.equals(user, username);
            boolean online = currentOnlineSet.contains(user);
            next.add(new ConversationItem(
                    user,
                    Kind.USER,
                    user,
                    isSelf ? "Tài khoản hiện tại" : (online ? "Đang trực tuyến" : "Ngoại tuyến"),
                    online,
                    isSelf,
                    unreadCounts.getOrDefault(user, 0)
            ));
        }

        updatingSidebar = true;
        try {
            sidebarItems.setAll(next);
            selectCurrentKeyInList();
        } finally {
            updatingSidebar = false;
        }
    }

    private void restoreSidebarSelection() {
        updatingSidebar = true;
        try {
            selectCurrentKeyInList();
        } finally {
            updatingSidebar = false;
        }
    }

    private void selectCurrentKeyInList() {
        ObservableList<ConversationItem> visibleItems = conversationList.getItems();
        for (int i = 0; i < visibleItems.size(); i++) {
            if (Objects.equals(visibleItems.get(i).key(), currentKey)) {
                conversationList.getSelectionModel().select(i);
                return;
            }
        }
    }

    private void sendMessage() {
        String content = inputField.getText().trim();
        if (content.isEmpty() || ADMIN_KEY.equals(currentKey)) {
            return;
        }
        String targetReceiver = ROOM_KEY.equals(currentKey) ? null : currentKey;
        OpCode code = targetReceiver == null ? OpCode.CHAT_GROUP : OpCode.CHAT_MSG;
        ChatMessage msg = new ChatMessage(code, username, targetReceiver, content);
        msg.setSenderEmail(userEmail);
        inputField.clear();

        sendAsync(msg);
    }

    private void promptAndJoinRoom() {
        TextInputDialog dialog = new TextInputDialog(currentRoom);
        dialog.setTitle("Chuyển phòng chat");
        dialog.setHeaderText("Tạo hoặc tham gia phòng chat");
        dialog.setContentText("Tên phòng (tối đa " + NetworkConstants.MAX_ROOM_NAME_LENGTH + " ký tự, không khoảng trắng):");
        ChatStyles.apply(dialog.getDialogPane());
        dialog.showAndWait().ifPresent(roomName -> {
            String trimmed = roomName.trim();
            if (!trimmed.isEmpty()) {
                sendAsync(new ChatMessage(OpCode.JOIN_ROOM, username, trimmed, trimmed));
            }
        });
    }

    private void sendLeaveRoom() {
        sendAsync(new ChatMessage(OpCode.LEAVE_ROOM, username, currentRoom, ""));
    }

    private void sendAsync(ChatMessage msg) {
        Thread.ofVirtual().name("chat-client-send").start(() -> {
            try {
                writePacket(msg);
            } catch (IOException e) {
                Platform.runLater(() -> showNotification("Không thể gửi gói tin: " + e.getMessage()));
            }
        });
    }

    private void writePacket(ChatMessage msg) throws IOException {
        writeLock.lock();
        try {
            if (out == null || connectionClosed) {
                throw new IOException("Chưa kết nối tới Server.");
            }
            out.writeObject(msg);
            out.flush();
        } finally {
            writeLock.unlock();
        }
    }

    private void selectAndUploadFile(Stage stage) {
        if (ADMIN_KEY.equals(currentKey)) {
            return;
        }
        FileChooser fileChooser = new FileChooser();
        File selectedFile = fileChooser.showOpenDialog(stage);
        if (selectedFile == null) {
            return;
        }
        String targetUploadUrl = (uploadApiUrl != null && !uploadApiUrl.isBlank())
                ? uploadApiUrl
                : "http://" + serverHost + ":" + NetworkConstants.HTTP_FILE_PORT + "/upload";
        String targetReceiver = ROOM_KEY.equals(currentKey) ? null : currentKey;
        OpCode code = targetReceiver == null ? OpCode.CHAT_GROUP : OpCode.CHAT_MSG;

        Thread.ofVirtual().name("chat-file-upload").start(() -> {
            String fileUrl = HttpUploadClient.uploadFile(selectedFile, targetUploadUrl);
            if (fileUrl != null) {
                try {
                    writePacket(new ChatMessage(code, username, targetReceiver, fileUrl));
                } catch (IOException e) {
                    Platform.runLater(() -> showNotification("Lỗi gửi liên kết tệp: " + e.getMessage()));
                }
            } else {
                Platform.runLater(() -> showNotification("Tải tệp lên thất bại. Kiểm tra dịch vụ HTTP File Server."));
            }
        });
    }

    private void closeConnection() {
        closeChatSocket();
        adminListener.close();
        stopBuzzListener();
    }

    private synchronized void closeChatSocket() {
        connectionClosed = true;
        if (sslSocket != null) {
            try {
                sslSocket.close();
            } catch (IOException e) {
                System.err.println("Could not close chat socket: " + e.getMessage());
            }
        }
    }

    // --- BUZZ FUNCTIONS ---
    private synchronized void initBuzzListener() {
        if (connectionClosed) {
            return;
        }
        try {
            buzzSocket = new DatagramSocket(NetworkConstants.UDP_BUZZ_PORT);
            Thread.ofVirtual().name("buzz-listener").start(this::listenForBuzz);
        } catch (SocketException e) {
            System.err.println("Không thể khởi động Buzz Listener (port " + NetworkConstants.UDP_BUZZ_PORT + " đang bận).");
        }
    }

    private void listenForBuzz() {
        byte[] buffer = new byte[1024];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        while (buzzSocket != null && !buzzSocket.isClosed()) {
            try {
                buzzSocket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                if ("BUZZ".equals(msg)) {
                    Platform.runLater(() -> vibrateWindow(mainStage));
                    playBuzzSound();
                }
            } catch (IOException e) {
                if (buzzSocket != null && !buzzSocket.isClosed()) {
                    System.err.println("Buzz listener error: " + e.getMessage());
                }
            }
        }
    }

    private void sendBuzz() {
        if (ROOM_KEY.equals(currentKey) || ADMIN_KEY.equals(currentKey)) {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle("Buzz");
            alert.setHeaderText(null);
            alert.setContentText("Vui lòng chọn một người dùng cụ thể để BUZZ.");
            alert.showAndWait();
            return;
        }
        String targetIP = userIpMap.getOrDefault(currentKey, "127.0.0.1");
        Thread.ofVirtual().name("buzz-sender").start(() -> {
            try (DatagramSocket socket = new DatagramSocket()) {
                byte[] data = "BUZZ".getBytes(StandardCharsets.UTF_8);
                DatagramPacket packet = new DatagramPacket(
                        data, data.length, InetAddress.getByName(targetIP), NetworkConstants.UDP_BUZZ_PORT);
                socket.send(packet);
            } catch (Exception e) {
                Platform.runLater(() -> showNotification("Không gửi được BUZZ: " + e.getMessage()));
            }
        });
    }

    private void vibrateWindow(Stage stage) {
        if (stage == null) {
            return;
        }
        double originalX = stage.getX();
        double originalY = stage.getY();
        Thread.ofVirtual().name("buzz-vibrate").start(() -> {
            try {
                for (int i = 0; i < 10; i++) {
                    Platform.runLater(() -> {
                        stage.setX(originalX + (Math.random() * 10 - 5));
                        stage.setY(originalY + (Math.random() * 10 - 5));
                    });
                    Thread.sleep(50);
                }
                Platform.runLater(() -> {
                    stage.setX(originalX);
                    stage.setY(originalY);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void playBuzzSound() {
        try {
            Toolkit.getDefaultToolkit().beep();
        } catch (Exception ignored) {
        }
    }

    private void stopBuzzListener() {
        if (buzzSocket != null && !buzzSocket.isClosed()) {
            buzzSocket.close();
        }
    }

    private void showNotification(String message) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("Thông báo");
            alert.setHeaderText(null);
            alert.setContentText(message);
            alert.showAndWait();
        });
    }

    private void loadRuntimeConfig() {
        String envHost = System.getenv("CHAT_HOST");
        if (envHost != null && !envHost.isBlank()) {
            serverHost = envHost.trim();
        }
        serverPort = parseValidPort(System.getenv("CHAT_PORT"), serverPort);
        String envUpload = System.getenv("CHAT_UPLOAD_URL");
        if (envUpload != null && !envUpload.isBlank()) {
            uploadApiUrl = envUpload.trim();
        }
        if (getParameters() != null) {
            var rawArgs = getParameters().getRaw();
            for (int i = 0; i < rawArgs.size(); i++) {
                String arg = rawArgs.get(i);
                if ("--host".equals(arg) && i + 1 < rawArgs.size()) {
                    serverHost = rawArgs.get(++i).trim();
                } else if ("--port".equals(arg) && i + 1 < rawArgs.size()) {
                    serverPort = parseValidPort(rawArgs.get(++i), serverPort);
                } else if ("--upload-url".equals(arg) && i + 1 < rawArgs.size()) {
                    uploadApiUrl = rawArgs.get(++i).trim();
                }
            }
        }
    }

    private static int parseValidPort(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return (parsed >= 1 && parsed <= 65535) ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static void main(String[] args) {
        launch(args);
    }

    private void showEnlargedImage(Image image) {
        if (image == null || image.isError()) {
            return;
        }
        final Stage dialog = new Stage();
        dialog.initModality(Modality.NONE);
        dialog.initOwner(mainStage);
        dialog.setTitle("Xem ảnh");

        ImageView hugeImageView = new ImageView(image);
        hugeImageView.setPreserveRatio(true);

        Rectangle2D screenBounds = Screen.getPrimary().getVisualBounds();
        double maxWidth = screenBounds.getWidth() * 0.9;
        double maxHeight = screenBounds.getHeight() * 0.9;
        if (image.getWidth() > maxWidth || image.getHeight() > maxHeight) {
            hugeImageView.setFitWidth(maxWidth);
            hugeImageView.setFitHeight(maxHeight);
        }

        StackPane rootPane = new StackPane(hugeImageView);
        rootPane.setStyle("-fx-background-color: rgba(15, 23, 42, 0.92);");
        rootPane.setAlignment(Pos.CENTER);
        rootPane.setOnMouseClicked(e -> dialog.close());
        hugeImageView.setOnMouseClicked(e -> e.consume());

        Scene dialogScene = new Scene(rootPane);
        dialogScene.setFill(Color.TRANSPARENT);
        dialogScene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                dialog.close();
            }
        });

        dialog.setScene(dialogScene);
        dialog.initStyle(StageStyle.TRANSPARENT);
        dialog.setMaximized(true);
        dialog.show();
    }
}
