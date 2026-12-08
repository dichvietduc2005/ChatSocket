package com.chat.client.controller;

import com.chat.client.network.TcpClient;
import com.chat.client.ui.ChatStyles;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.EventHandler;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

import java.io.IOException;

public class ConnectController {
    @FXML
    private TextField txtIp;
    @FXML
    private TextField txtPort;
    @FXML
    private TextField txtName;
    @FXML
    private Label lblStatus;
    @FXML
    private Label lblDiscoveryStatus;
    @FXML
    private Button btnConnect;
    @FXML
    private VBox discoveryRow;

    private DiscoveryControls discovery;

    @FXML
    public void initialize() {
        discovery = new DiscoveryControls(txtIp, txtPort, lblDiscoveryStatus);
        discoveryRow.getChildren().addFirst(discovery);
        btnConnect.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null) {
                ChatStyles.apply(newScene);
            }
        });
    }

    @FXML
    public void handleConnect(ActionEvent event) {
        String ip = txtIp.getText().strip();
        String name = txtName.getText().strip();
        int port;
        try {
            port = Integer.parseInt(txtPort.getText().strip());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            lblStatus.setText("Nhập cổng từ 1 đến 65535.");
            return;
        }
        if (name.isEmpty() || ip.isEmpty()) {
            lblStatus.setText("Nhập địa chỉ server và tên hiển thị.");
            return;
        }

        Scene loginScene = btnConnect.getScene();
        Stage stage = (Stage) loginScene.getWindow();
        TcpClient client = new TcpClient();
        EventHandler<WindowEvent> cancel = hidden -> {
            discovery.dispose();
            client.closeConnection();
        };
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, cancel);
        btnConnect.setDisable(true);
        lblStatus.setText("Đang kết nối TLS…");

        Thread.ofVirtual().name("chat-client-connect").start(() -> {
            try {
                client.connect(ip, port, name);
                Platform.runLater(() -> {
                    stage.removeEventHandler(WindowEvent.WINDOW_HIDDEN, cancel);
                    if (!stage.isShowing() || stage.getScene() != loginScene) {
                        client.closeConnection();
                        return;
                    }
                    openChat(stage, client, name, ip, port);
                });
            } catch (Exception e) {
                client.closeConnection();
                Platform.runLater(() -> {
                    stage.removeEventHandler(WindowEvent.WINDOW_HIDDEN, cancel);
                    if (stage.isShowing() && stage.getScene() == loginScene) {
                        lblStatus.setText("Kết nối TLS thất bại: " + e.getMessage());
                        btnConnect.setDisable(false);
                    }
                });
            }
        });
    }

    private void openChat(Stage stage, TcpClient client, String name, String host, int port) {
        Scene chatScene;
        ChatController controller;
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/chat/client/view/chat_view.fxml"));
            Parent root = loader.load();
            controller = loader.getController();
            controller.setClient(client, name, host, port);
            chatScene = new Scene(root);
            ChatStyles.apply(chatScene);
        } catch (IOException | RuntimeException e) {
            client.closeConnection();
            lblStatus.setText("Lỗi tải giao diện chat.");
            btnConnect.setDisable(false);
            return;
        }

        discovery.dispose();
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, e -> client.closeConnection());
        stage.setScene(chatScene);
        stage.setTitle("ChatSocket — " + name);
        client.initBuzzListener(stage);
        client.startMulticastListener(controller.getNotificationArea());
        client.startReceiving();
    }
}
