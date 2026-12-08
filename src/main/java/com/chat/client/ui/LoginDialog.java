package com.chat.client.ui;

import com.chat.client.controller.DiscoveryControls;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Optional;

/**
 * Styled JavaFX login dialog with real-time port validation and embedded LAN DiscoveryControls.
 */
public final class LoginDialog {
    public record LoginResult(String username, String email, String host, int port) {
    }

    private LoginDialog() {
    }

    public static Optional<LoginResult> showAndWait(String defaultHost, int defaultPort) {
        Dialog<LoginResult> dialog = new Dialog<>();
        dialog.setTitle("ChatSocket — Đăng nhập");

        var pane = dialog.getDialogPane();
        pane.getStyleClass().add("login-dialog-pane");
        ChatStyles.apply(pane);

        ButtonType connectButtonType = new ButtonType("Kết nối TLS", ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(connectButtonType, ButtonType.CANCEL);

        VBox content = new VBox(16);
        content.setPadding(new Insets(22, 24, 18, 24));

        // Header
        HBox headerRow = new HBox(10);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        VBox titleCol = new VBox(2);
        Label titleLabel = new Label("ChatSocket");
        titleLabel.getStyleClass().add("login-title");
        Label subtitleLabel = new Label("Ứng dụng Chat Multi-Client & Thông báo LAN");
        subtitleLabel.getStyleClass().add("login-subtitle");
        titleCol.getChildren().addAll(titleLabel, subtitleLabel);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label tlsBadge = new Label("TLS Pinning");
        tlsBadge.getStyleClass().add("tls-badge");
        headerRow.getChildren().addAll(titleCol, spacer, tlsBadge);
        headerRow.getStyleClass().add("login-header");

        // Form GridPane (following FXDocs GridPane ColumnConstraints pattern)
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);

        ColumnConstraints labelCol = new ColumnConstraints();
        labelCol.setMinWidth(95);
        ColumnConstraints inputCol = new ColumnConstraints();
        inputCol.setHgrow(Priority.ALWAYS);
        inputCol.setMinWidth(280);
        grid.getColumnConstraints().addAll(labelCol, inputCol);

        TextField usernameField = new TextField("User" + (int) (Math.random() * 900 + 100));
        usernameField.setPromptText("Nhập tên hiển thị (ví dụ: Thinh)");
        usernameField.getStyleClass().add("form-field");

        TextField emailField = new TextField();
        emailField.setPromptText("Tùy chọn (nhận thông báo khi offline)");
        emailField.getStyleClass().add("form-field");

        TextField ipField = new TextField(defaultHost);
        ipField.setPromptText("127.0.0.1 hoặc IP LAN");
        ipField.getStyleClass().add("form-field");

        TextField portField = new TextField(Integer.toString(defaultPort));
        portField.setPromptText("1–65535 (mặc định 8889)");
        portField.getStyleClass().add("form-field");

        Label discoveryStatus = new Label("Đang tìm server trong mạng nội bộ...");
        discoveryStatus.getStyleClass().add("form-hint");
        discoveryStatus.setWrapText(true);

        DiscoveryControls discovery = new DiscoveryControls(ipField, portField, discoveryStatus);

        Label validationHint = new Label();
        validationHint.getStyleClass().add("form-error");
        validationHint.managedProperty().bind(validationHint.visibleProperty());
        validationHint.setVisible(false);

        grid.add(formLabel("Tên hiển thị"), 0, 0);
        grid.add(usernameField, 1, 0);
        grid.add(formLabel("Email"), 0, 1);
        grid.add(emailField, 1, 1);
        grid.add(formLabel("Server IP"), 0, 2);
        grid.add(ipField, 1, 2);
        grid.add(formLabel("Cổng TLS"), 0, 3);
        grid.add(portField, 1, 3);
        grid.add(formLabel("Tìm LAN"), 0, 4);
        grid.add(discovery, 1, 4);
        grid.add(discoveryStatus, 1, 5);
        grid.add(validationHint, 1, 6);

        content.getChildren().addAll(headerRow, grid);
        pane.setContent(content);

        Node connectBtn = pane.lookupButton(connectButtonType);
        connectBtn.getStyleClass().add("primary-btn");

        Runnable validate = () -> {
            String user = usernameField.getText().trim();
            String host = ipField.getText().trim();
            Integer parsedPort = parsePort(portField.getText().trim());

            portField.getStyleClass().remove("form-field-invalid");
            if (user.isEmpty()) {
                validationHint.setText("Vui lòng nhập tên hiển thị.");
                validationHint.setVisible(true);
                connectBtn.setDisable(true);
            } else if (host.isEmpty()) {
                validationHint.setText("Vui lòng nhập địa chỉ Server.");
                validationHint.setVisible(true);
                connectBtn.setDisable(true);
            } else if (parsedPort == null) {
                portField.getStyleClass().add("form-field-invalid");
                validationHint.setText("Cổng phải là số nguyên từ 1 đến 65535.");
                validationHint.setVisible(true);
                connectBtn.setDisable(true);
            } else {
                validationHint.setVisible(false);
                connectBtn.setDisable(false);
            }
        };

        usernameField.textProperty().addListener((o, a, b) -> validate.run());
        ipField.textProperty().addListener((o, a, b) -> validate.run());
        portField.textProperty().addListener((o, a, b) -> validate.run());
        validate.run();

        Platform.runLater(usernameField::requestFocus);

        dialog.setResultConverter(btn -> {
            if (btn != connectButtonType) {
                return null;
            }
            Integer parsedPort = parsePort(portField.getText().trim());
            if (parsedPort == null || usernameField.getText().trim().isEmpty() || ipField.getText().trim().isEmpty()) {
                return null;
            }
            return new LoginResult(
                    usernameField.getText().trim(),
                    emailField.getText().trim(),
                    ipField.getText().trim(),
                    parsedPort
            );
        });

        try {
            return dialog.showAndWait();
        } finally {
            discovery.dispose();
        }
    }

    private static Label formLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("form-label");
        return label;
    }

    private static Integer parsePort(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            int port = Integer.parseInt(raw);
            return (port >= 1 && port <= 65535) ? port : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
