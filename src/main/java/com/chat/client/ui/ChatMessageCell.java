package com.chat.client.ui;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Reusable message bubble ListCell. All scene graph nodes and list-width bindings are created
 * once per cell instance to avoid allocation and listener leaks during ListView scrolling.
 */
public final class ChatMessageCell extends ListCell<ChatMessage> {
    private final String currentUsername;
    private final Consumer<Image> onImageClick;
    private final Consumer<String> onOpenUrl;

    private final HBox systemRow = new HBox();
    private final Label systemPill = new Label();

    private final HBox messageRow = new HBox(8);
    private final StackPane senderAvatar = new StackPane();
    private final Circle avatarBg = new Circle(14, Color.web("#64748b"));
    private final Label avatarText = new Label();

    private final VBox bubbleCol = new VBox(3);
    private final HBox metaRow = new HBox(6);
    private final Label senderLabel = new Label();
    private final Label timeLabel = new Label();

    private final Label textBubble = new Label();
    private final ImageView imageView = new ImageView();
    private final Hyperlink fileLink = new Hyperlink();

    private Image currentImage;
    private String currentImageUrl;
    private String currentFileUrl;

    public ChatMessageCell(String currentUsername, Consumer<Image> onImageClick, Consumer<String> onOpenUrl) {
        this.currentUsername = currentUsername;
        this.onImageClick = onImageClick;
        this.onOpenUrl = onOpenUrl;
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);

        systemRow.setAlignment(Pos.CENTER);
        systemPill.setWrapText(true);
        systemRow.getChildren().add(systemPill);

        avatarText.getStyleClass().add("avatar-initials");
        senderAvatar.getChildren().addAll(avatarBg, avatarText);
        senderAvatar.setMinSize(28, 28);
        senderAvatar.setMaxSize(28, 28);
        senderAvatar.managedProperty().bind(senderAvatar.visibleProperty());

        senderLabel.getStyleClass().add("msg-sender");
        timeLabel.getStyleClass().add("msg-time");
        metaRow.setAlignment(Pos.CENTER_LEFT);
        metaRow.getChildren().addAll(senderLabel, timeLabel);
        metaRow.managedProperty().bind(metaRow.visibleProperty());

        textBubble.setWrapText(true);
        textBubble.getStyleClass().add("bubble");
        textBubble.managedProperty().bind(textBubble.visibleProperty());

        imageView.setFitWidth(220);
        imageView.setPreserveRatio(true);
        imageView.setSmooth(true);
        imageView.setCursor(Cursor.HAND);
        imageView.managedProperty().bind(imageView.visibleProperty());
        imageView.setOnMousePressed(e -> {
            if (e.isPrimaryButtonDown() && currentImage != null && !currentImage.isError() && this.onImageClick != null) {
                e.consume();
                this.onImageClick.accept(currentImage);
            }
        });

        fileLink.getStyleClass().add("file-card");
        fileLink.managedProperty().bind(fileLink.visibleProperty());
        fileLink.setOnAction(e -> {
            if (currentFileUrl != null && this.onOpenUrl != null) {
                this.onOpenUrl.accept(currentFileUrl);
            }
        });

        bubbleCol.getChildren().addAll(metaRow, textBubble, imageView, fileLink);
        messageRow.setAlignment(Pos.BOTTOM_LEFT);
        messageRow.getChildren().addAll(senderAvatar, bubbleCol);

        listViewProperty().addListener((obs, oldList, newList) -> bindBubbleWidth(newList));
        bindBubbleWidth(getListView());
    }

    private void bindBubbleWidth(ListView<ChatMessage> listView) {
        textBubble.maxWidthProperty().unbind();
        systemPill.maxWidthProperty().unbind();
        if (listView != null) {
            textBubble.maxWidthProperty().bind(Bindings.createDoubleBinding(
                    () -> Math.min(480.0, Math.max(200.0, listView.getWidth() - 180.0)),
                    listView.widthProperty()
            ));
            systemPill.maxWidthProperty().bind(Bindings.createDoubleBinding(
                    () -> Math.min(520.0, Math.max(220.0, listView.getWidth() - 100.0)),
                    listView.widthProperty()
            ));
        } else {
            textBubble.setMaxWidth(420.0);
            systemPill.setMaxWidth(460.0);
        }
    }

    @Override
    protected void updateItem(ChatMessage msg, boolean empty) {
        super.updateItem(msg, empty);
        if (empty || msg == null) {
            currentImage = null;
            currentImageUrl = null;
            currentFileUrl = null;
            setText(null);
            setGraphic(null);
            return;
        }

        OpCode op = msg.getOpCode();
        if (op == OpCode.LEFT || op == OpCode.JOIN_ROOM || op == OpCode.LEAVE_ROOM || op == OpCode.ERROR) {
            renderSystemMessage(msg, op);
            return;
        }

        String sender = msg.getSender() != null ? msg.getSender() : "System";
        boolean isAdmin = op == OpCode.ADMIN_NOTIFICATION;
        boolean isPrivate = op == OpCode.CHAT_MSG;
        boolean isMe = !isAdmin && currentUsername != null && Objects.equals(currentUsername, sender);

        messageRow.setAlignment(isMe ? Pos.BOTTOM_RIGHT : Pos.BOTTOM_LEFT);
        bubbleCol.setAlignment(isMe ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        metaRow.setAlignment(isMe ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);

        if (isMe) {
            senderAvatar.setVisible(false);
            senderLabel.setText("Bạn");
        } else {
            senderAvatar.setVisible(true);
            avatarBg.setFill(isAdmin ? Color.web("#dc2626") : avatarColorFor(sender));
            avatarText.setText(isAdmin ? "!" : ChatStyles.initials(sender));
            senderLabel.setText(isAdmin ? "THÔNG BÁO KHẨN CẤP (ADMIN)" : sender);
        }

        String timeText = ChatStyles.formatTime(msg.getTimestamp());
        timeLabel.setText(timeText);
        timeLabel.setVisible(!timeText.isEmpty());
        metaRow.setVisible(!isMe || !timeText.isEmpty());

        String content = msg.getContent() != null ? msg.getContent() : "";
        if (ChatStyles.isImageUrl(content)) {
            textBubble.setVisible(false);
            fileLink.setVisible(false);
            currentFileUrl = null;
            if (!Objects.equals(currentImageUrl, content)) {
                currentImageUrl = content;
                currentImage = new Image(content, true);
                imageView.setImage(currentImage);
            }
            imageView.setVisible(true);
        } else if (ChatStyles.isFileUrl(content)) {
            textBubble.setVisible(false);
            imageView.setVisible(false);
            currentImageUrl = null;
            currentImage = null;
            currentFileUrl = content;
            fileLink.setText("Tệp đính kèm: " + ChatStyles.extractCleanFileName(content));
            fileLink.setVisible(true);
        } else {
            imageView.setVisible(false);
            fileLink.setVisible(false);
            currentImageUrl = null;
            currentImage = null;
            currentFileUrl = null;

            textBubble.getStyleClass().removeAll(
                    "bubble-mine", "bubble-other", "bubble-private-mine", "bubble-private-other", "bubble-admin"
            );
            if (isAdmin) {
                textBubble.getStyleClass().add("bubble-admin");
            } else if (isPrivate) {
                textBubble.getStyleClass().add(isMe ? "bubble-private-mine" : "bubble-private-other");
            } else {
                textBubble.getStyleClass().add(isMe ? "bubble-mine" : "bubble-other");
            }
            textBubble.setText(content);
            textBubble.setVisible(true);
        }

        setText(null);
        setGraphic(messageRow);
    }

    private void renderSystemMessage(ChatMessage msg, OpCode op) {
        currentImage = null;
        currentImageUrl = null;
        currentFileUrl = null;
        systemPill.getStyleClass().removeAll("system-pill", "system-pill-error");
        systemPill.getStyleClass().add(op == OpCode.ERROR ? "system-pill-error" : "system-pill");
        String prefix = switch (op) {
            case JOIN_ROOM -> "Phòng: ";
            case LEAVE_ROOM -> "Rời phòng: ";
            case LEFT -> "Ngắt kết nối: ";
            case ERROR -> "Lỗi: ";
            default -> "";
        };
        String time = ChatStyles.formatTime(msg.getTimestamp());
        String body = msg.getContent() != null ? msg.getContent() : "";
        systemPill.setText(time.isEmpty() ? prefix + body : prefix + body + "  (" + time + ")");
        setText(null);
        setGraphic(systemRow);
    }

    private static Color avatarColorFor(String name) {
        Color[] palette = {
                Color.web("#0891b2"),
                Color.web("#059669"),
                Color.web("#7c3aed"),
                Color.web("#db2777"),
                Color.web("#ea580c")
        };
        return palette[Math.floorMod(name.hashCode(), palette.length)];
    }
}
