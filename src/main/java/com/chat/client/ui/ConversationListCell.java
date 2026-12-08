package com.chat.client.ui;

import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

/**
 * Reusable sidebar ListCell following OpenJFX cell recycling guidelines:
 * all child nodes are allocated once in the constructor and updated in place inside updateItem.
 */
public final class ConversationListCell extends ListCell<ConversationItem> {
    private static final Color[] AVATAR_COLORS = {
            Color.web("#2563eb"),
            Color.web("#0891b2"),
            Color.web("#059669"),
            Color.web("#7c3aed"),
            Color.web("#db2777"),
            Color.web("#ea580c")
    };

    private final HBox root = new HBox(10);
    private final StackPane avatarWrap = new StackPane();
    private final Circle avatarBg = new Circle(17);
    private final Label avatarInitials = new Label();
    private final Circle statusDot = new Circle(5);
    private final VBox textCol = new VBox(2);
    private final Label titleLabel = new Label();
    private final Label subtitleLabel = new Label();
    private final Region spacer = new Region();
    private final Label unreadBadge = new Label();

    public ConversationListCell() {
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);

        avatarInitials.getStyleClass().add("avatar-initials");
        statusDot.setStroke(Color.WHITE);
        statusDot.setStrokeWidth(1.5);
        StackPane.setAlignment(statusDot, Pos.BOTTOM_RIGHT);
        avatarWrap.getChildren().addAll(avatarBg, avatarInitials, statusDot);
        avatarWrap.setMinSize(36, 36);
        avatarWrap.setMaxSize(36, 36);

        titleLabel.getStyleClass().add("conv-title");
        subtitleLabel.getStyleClass().add("conv-subtitle");
        textCol.getChildren().addAll(titleLabel, subtitleLabel);
        textCol.setAlignment(Pos.CENTER_LEFT);

        HBox.setHgrow(spacer, Priority.ALWAYS);

        unreadBadge.getStyleClass().add("unread-badge");
        unreadBadge.managedProperty().bind(unreadBadge.visibleProperty());
        subtitleLabel.managedProperty().bind(subtitleLabel.visibleProperty());

        root.setAlignment(Pos.CENTER_LEFT);
        root.getStyleClass().add("conversation-cell");
        root.getChildren().addAll(avatarWrap, textCol, spacer, unreadBadge);
    }

    @Override
    protected void updateItem(ConversationItem item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setText(null);
            setGraphic(null);
            return;
        }

        titleLabel.getStyleClass().removeAll("conv-title", "conv-title-muted");
        switch (item.kind()) {
            case ROOM -> {
                avatarBg.setFill(Color.web("#2563eb"));
                avatarInitials.setText("#");
                statusDot.setVisible(false);
                titleLabel.setText(item.displayName());
                titleLabel.getStyleClass().add("conv-title");
            }
            case ADMIN -> {
                avatarBg.setFill(Color.web("#dc2626"));
                avatarInitials.setText("!");
                statusDot.setVisible(false);
                titleLabel.setText(item.displayName());
                titleLabel.getStyleClass().add("conv-title");
            }
            case USER -> {
                avatarBg.setFill(item.online() ? avatarColorFor(item.key()) : Color.web("#94a3b8"));
                avatarInitials.setText(ChatStyles.initials(item.key()));
                statusDot.setVisible(true);
                statusDot.setFill(item.online() ? Color.web("#22c55e") : Color.web("#ef4444"));
                titleLabel.setText(item.self() ? item.displayName() + " (Bạn)" : item.displayName());
                titleLabel.getStyleClass().add(item.online() && !item.self() ? "conv-title" : "conv-title-muted");
            }
        }

        String sub = item.subtitle();
        subtitleLabel.setText(sub);
        subtitleLabel.setVisible(sub != null && !sub.isBlank());

        if (item.unreadCount() > 0) {
            unreadBadge.setText(item.unreadCount() > 99 ? "99+" : Integer.toString(item.unreadCount()));
            unreadBadge.setVisible(true);
        } else {
            unreadBadge.setVisible(false);
        }

        setText(null);
        setGraphic(root);
    }

    private static Color avatarColorFor(String key) {
        int idx = Math.floorMod(key.hashCode(), AVATAR_COLORS.length);
        return AVATAR_COLORS[idx];
    }
}
