package com.chat.client.controller;

import com.chat.client.network.HttpUploadClient;
import com.chat.client.network.TcpClient;
import com.chat.client.ui.ChatMessageCell;
import com.chat.client.ui.ChatStyles;
import com.chat.client.ui.ConversationItem;
import com.chat.client.ui.ConversationItem.Kind;
import com.chat.client.ui.ConversationListCell;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.css.PseudoClass;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.awt.Desktop;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class ChatController {
    private static final String ROOM_KEY = "__ROOM__";
    private static final PseudoClass PC_CONNECTED = PseudoClass.getPseudoClass("connected");

    @FXML
    private ListView<ConversationItem> userList;
    @FXML
    private ListView<ChatMessage> messageList;
    @FXML
    private TextArea txtNotification;
    @FXML
    private TextField txtInput;
    @FXML
    private Label lblCurrentUser;
    @FXML
    private Label lblRoom;
    @FXML
    private Label lblTargetTitle;
    @FXML
    private Label lblTargetSubtitle;
    @FXML
    private Label lblConnectionBadge;
    @FXML
    private Button btnLeaveRoom;
    @FXML
    private Button btnBuzz;
    @FXML
    private Button btnSend;

    private final ObservableList<ConversationItem> sidebarItems = FXCollections.observableArrayList();
    private final Map<String, ObservableList<ChatMessage>> conversations = new HashMap<>();
    private final Map<String, String> userIPMap = new HashMap<>();
    private final Set<String> onlineUsernames = new LinkedHashSet<>();

    private TcpClient client;
    private String myName;
    private String serverHost = NetworkConstants.DEFAULT_CLIENT_HOST;
    private int serverPort = NetworkConstants.TCP_SSL_PORT;
    private String currentRoom = NetworkConstants.DEFAULT_ROOM;
    private String currentKey = ROOM_KEY;
    private boolean updatingSidebar;

    @FXML
    public void initialize() {
        VBox emptyState = new VBox(6);
        emptyState.setAlignment(Pos.CENTER);
        Label title = new Label("Chưa có tin nhắn nào");
        title.getStyleClass().add("empty-state-title");
        Label subtitle = new Label("Hãy bắt đầu cuộc trò chuyện hoặc dùng /join <phòng> để đổi phòng.");
        subtitle.getStyleClass().add("empty-state-subtitle");
        emptyState.getChildren().addAll(title, subtitle);

        messageList.setPlaceholder(emptyState);
        userList.setItems(sidebarItems);
        userList.setCellFactory(list -> new ConversationListCell());

        userList.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, selected) -> {
            if (updatingSidebar || selected == null || (selected.kind() == Kind.USER && selected.self())) {
                return;
            }
            currentKey = selected.key();
            if (selected.kind() == Kind.ROOM) {
                lblTargetTitle.setText("#" + currentRoom);
                lblTargetSubtitle.setText("Phòng chat nhóm • Hỗ trợ /join <phòng> và /leave");
                txtInput.setPromptText("Nhập tin nhắn vào #" + currentRoom + "...");
                btnBuzz.setDisable(true);
            } else {
                lblTargetTitle.setText(selected.displayName());
                lblTargetSubtitle.setText("Đang nhắn tin riêng 1-1");
                txtInput.setPromptText("Nhắn tin riêng cho " + selected.displayName() + "...");
                btnBuzz.setDisable(false);
            }
            switchConversation(currentKey);
        });
    }

    public void setClient(TcpClient client, String name) {
        setClient(client, name, NetworkConstants.DEFAULT_CLIENT_HOST, NetworkConstants.TCP_SSL_PORT);
    }

    public void setClient(TcpClient client, String name, String host, int port) {
        this.client = client;
        this.myName = name;
        this.serverHost = (host == null || host.isBlank()) ? NetworkConstants.DEFAULT_CLIENT_HOST : host;
        this.serverPort = port > 0 ? port : NetworkConstants.TCP_SSL_PORT;

        lblCurrentUser.setText(name);
        lblConnectionBadge.pseudoClassStateChanged(PC_CONNECTED, true);
        lblConnectionBadge.setText("TLS • " + this.serverHost + ":" + this.serverPort);

        conversations.put(ROOM_KEY, FXCollections.observableArrayList());
        messageList.setCellFactory(list -> new ChatMessageCell(name, this::showEnlargedImage, this::openExternalUrl));
        messageList.setItems(conversations.get(ROOM_KEY));

        rebuildSidebar();
        userList.getSelectionModel().selectFirst();
        client.setOnMessageReceived(this::processMessage);
    }

    public TextArea getNotificationArea() {
        return txtNotification;
    }

    private void processMessage(ChatMessage msg) {
        switch (msg.getOpCode()) {
            case JOIN_ROOM -> {
                String room = extractRoomName(msg);
                if (room != null && !room.isBlank()) {
                    Platform.runLater(() -> applyRoom(room));
                }
                appendMessage(ROOM_KEY, msg);
            }
            case LEAVE_ROOM -> {
                String room = (msg.getReceiver() != null && !msg.getReceiver().isBlank())
                        ? msg.getReceiver().trim()
                        : NetworkConstants.DEFAULT_ROOM;
                Platform.runLater(() -> applyRoom(room));
                appendMessage(ROOM_KEY, msg);
            }
            case CHAT_GROUP, LEFT, ERROR -> appendMessage(ROOM_KEY, msg);
            case CHAT_MSG -> {
                String targetKey = Objects.equals(msg.getSender(), myName) ? msg.getReceiver() : msg.getSender();
                appendMessage(targetKey, msg);
            }
            case USER_LIST -> {
                userIPMap.clear();
                onlineUsernames.clear();
                if (msg.getContent() != null && !msg.getContent().isBlank()) {
                    for (String userInfo : msg.getContent().split(",")) {
                        String[] parts = userInfo.trim().split(":", 2);
                        String username = parts[0].trim();
                        if (!username.isEmpty()) {
                            onlineUsernames.add(username);
                            if (parts.length > 1) {
                                userIPMap.put(username, parts[1].trim());
                            }
                        }
                    }
                }
                Platform.runLater(this::rebuildSidebar);
            }
            default -> {
            }
        }
    }

    private void applyRoom(String room) {
        currentRoom = room;
        lblRoom.setText("#" + room);
        btnLeaveRoom.setVisible(!NetworkConstants.DEFAULT_ROOM.equals(room));
        if (ROOM_KEY.equals(currentKey)) {
            lblTargetTitle.setText("#" + room);
            txtInput.setPromptText("Nhập tin nhắn vào #" + room + "...");
        }
        rebuildSidebar();
    }

    private static String extractRoomName(ChatMessage msg) {
        if (msg.getReceiver() != null && !msg.getReceiver().isBlank()) {
            return msg.getReceiver().trim();
        }
        String content = msg.getContent();
        if (content != null && content.startsWith("JOINED ")) {
            return content.substring(7).trim();
        }
        return null;
    }

    private void appendMessage(String key, ChatMessage msg) {
        if (key == null || key.isBlank()) {
            return;
        }
        Platform.runLater(() -> {
            ObservableList<ChatMessage> list = conversations.computeIfAbsent(key, k -> FXCollections.observableArrayList());
            list.add(msg);
            if (Objects.equals(currentKey, key) && !list.isEmpty()) {
                messageList.scrollTo(list.size() - 1);
            }
        });
    }

    private void switchConversation(String key) {
        ObservableList<ChatMessage> list = conversations.computeIfAbsent(key, k -> FXCollections.observableArrayList());
        messageList.setItems(list);
        if (!list.isEmpty()) {
            messageList.scrollTo(list.size() - 1);
        }
    }

    private void rebuildSidebar() {
        List<ConversationItem> next = new ArrayList<>();
        next.add(new ConversationItem(ROOM_KEY, Kind.ROOM, "#" + currentRoom, "Phòng chat nhóm", true, false, 0));
        for (String user : onlineUsernames) {
            boolean self = Objects.equals(user, myName);
            next.add(new ConversationItem(
                    user,
                    Kind.USER,
                    user,
                    self ? "Tài khoản hiện tại" : "Đang trực tuyến",
                    true,
                    self,
                    0
            ));
        }
        updatingSidebar = true;
        try {
            sidebarItems.setAll(next);
            for (int i = 0; i < sidebarItems.size(); i++) {
                if (Objects.equals(sidebarItems.get(i).key(), currentKey)) {
                    userList.getSelectionModel().select(i);
                    return;
                }
            }
            userList.getSelectionModel().selectFirst();
        } finally {
            updatingSidebar = false;
        }
    }

    @FXML
    public void handleSend(ActionEvent event) {
        String content = txtInput.getText().trim();
        if (content.isEmpty() || client == null) {
            return;
        }
        ChatMessage msg;
        if (!ROOM_KEY.equals(currentKey)) {
            msg = new ChatMessage(OpCode.CHAT_MSG, myName, currentKey, content);
        } else {
            msg = new ChatMessage(OpCode.CHAT_GROUP, myName, content);
        }
        txtInput.clear();
        Thread.ofVirtual().name("chat-fxml-send").start(() -> client.sendMessage(msg));
    }

    @FXML
    public void handleJoinRoom(ActionEvent event) {
        if (client == null) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog(currentRoom);
        dialog.setTitle("Chuyển phòng chat");
        dialog.setHeaderText("Tạo hoặc tham gia phòng chat");
        dialog.setContentText("Tên phòng (tối đa " + NetworkConstants.MAX_ROOM_NAME_LENGTH + " ký tự, không khoảng trắng):");
        ChatStyles.apply(dialog.getDialogPane());
        dialog.showAndWait().ifPresent(roomName -> {
            String trimmed = roomName.trim();
            if (!trimmed.isEmpty()) {
                ChatMessage join = new ChatMessage(OpCode.JOIN_ROOM, myName, trimmed, trimmed);
                Thread.ofVirtual().name("chat-fxml-join").start(() -> client.sendMessage(join));
            }
        });
    }

    @FXML
    public void handleLeaveRoom(ActionEvent event) {
        if (client == null) {
            return;
        }
        ChatMessage leave = new ChatMessage(OpCode.LEAVE_ROOM, myName, currentRoom, "");
        Thread.ofVirtual().name("chat-fxml-leave").start(() -> client.sendMessage(leave));
    }

    @FXML
    public void handleBuzz(ActionEvent event) {
        if (ROOM_KEY.equals(currentKey) || client == null) {
            appendMessage(ROOM_KEY, new ChatMessage(OpCode.ERROR, "System", "Chọn một thành viên để gửi BUZZ."));
            return;
        }
        String targetIP = userIPMap.getOrDefault(currentKey, "127.0.0.1");
        Thread.ofVirtual().name("chat-fxml-buzz").start(() -> client.sendBuzz(targetIP));
    }

    @FXML
    public void handleSendFile(ActionEvent event) {
        if (client == null) {
            return;
        }
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Chọn file để gửi");
        File file = fileChooser.showOpenDialog(txtInput.getScene().getWindow());
        if (file == null) {
            return;
        }
        String uploadUrl = "http://" + serverHost + ":" + NetworkConstants.HTTP_FILE_PORT + "/upload";
        String targetKey = currentKey;
        Thread.ofVirtual().name("chat-fxml-upload").start(() -> {
            String fileUrl = HttpUploadClient.uploadFile(file, uploadUrl);
            if (fileUrl != null) {
                ChatMessage msg = ROOM_KEY.equals(targetKey)
                        ? new ChatMessage(OpCode.CHAT_GROUP, myName, fileUrl)
                        : new ChatMessage(OpCode.CHAT_MSG, myName, targetKey, fileUrl);
                client.sendMessage(msg);
            } else {
                appendMessage(ROOM_KEY, new ChatMessage(OpCode.ERROR, "System", "Tải tệp lên thất bại."));
            }
        });
    }

    private void openExternalUrl(String url) {
        Thread.ofVirtual().name("chat-open-url").start(() -> {
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI.create(url));
                }
            } catch (Exception e) {
                System.err.println("Cannot open URL: " + e.getMessage());
            }
        });
    }

    private void showEnlargedImage(Image image) {
        if (image == null || image.isError()) {
            return;
        }
        Stage dialog = new Stage();
        dialog.initModality(Modality.NONE);
        if (messageList.getScene() != null) {
            dialog.initOwner(messageList.getScene().getWindow());
        }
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
        dialogScene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                dialog.close();
            }
        });

        dialog.setScene(dialogScene);
        dialog.initStyle(StageStyle.TRANSPARENT);
        dialog.setMaximized(true);
        dialog.show();
    }
}
