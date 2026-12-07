package com.chat.client.controller;

import com.chat.client.network.UdpDiscovery;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.Duration;

public final class DiscoveryControls extends HBox {
    private final ComboBox<UdpDiscovery.Server> servers = new ComboBox<>();

    public DiscoveryControls(TextField host, TextField port, Label status) {
        super(8);
        servers.setPromptText("Chọn server trong LAN");
        servers.setAccessibleText("Server tìm thấy trong mạng LAN");
        servers.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(servers, Priority.ALWAYS);

        Button scan = new Button("Tìm lại");
        getChildren().addAll(servers, scan);

        servers.valueProperty().addListener((property, previous, selected) -> {
            if (selected != null) {
                host.setText(selected.host());
                port.setText(Integer.toString(selected.port()));
            }
        });
        scan.setOnAction(event -> {
            String initialHost = host.getText();
            String initialPort = port.getText();
            scan.setDisable(true);
            PauseTransition cooldown = new PauseTransition(Duration.seconds(UdpDiscovery.REQUEST_INTERVAL_SECONDS));
            cooldown.setOnFinished(done -> scan.setDisable(false));
            cooldown.play();
            status.setText("Đang tìm server trong mạng nội bộ...");
            UdpDiscovery.discoverServers().whenComplete((found, error) -> Platform.runLater(() -> {
                if (error != null || found.isEmpty()) {
                    servers.getItems().clear();
                    status.setText("Chưa tìm thấy server. Bạn có thể thử lại hoặc nhập IP và cổng.");
                    return;
                }
                servers.getSelectionModel().clearSelection();
                servers.getItems().setAll(found);
                status.setText("Tìm thấy " + found.size() + " server trong mạng nội bộ.");
                if (initialHost.equals(host.getText()) && initialPort.equals(port.getText())) {
                    servers.getSelectionModel().selectFirst();
                }
            }));
        });
        scan.fire();
    }

    boolean isDiscovered(String host, int port) {
        return servers.getItems().stream().anyMatch(server -> server.host().equals(host) && server.port() == port);
    }
}