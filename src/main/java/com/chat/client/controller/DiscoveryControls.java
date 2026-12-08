package com.chat.client.controller;

import com.chat.client.network.UdpDiscovery;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.event.EventHandler;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.Duration;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class DiscoveryControls extends HBox {
    private final ComboBox<UdpDiscovery.Server> servers = new ComboBox<>();
    private final PauseTransition cooldown = new PauseTransition(Duration.seconds(UdpDiscovery.REQUEST_INTERVAL_SECONDS));
    private boolean disposed;
    private final EventHandler<WindowEvent> onHidden = event -> dispose();
    private final ChangeListener<Window> windowChanged = (property, previous, window) -> {
        if (previous != null) {
            previous.removeEventHandler(WindowEvent.WINDOW_HIDDEN, onHidden);
        }
        if (window != null && !disposed) {
            window.addEventHandler(WindowEvent.WINDOW_HIDDEN, onHidden);
        }
    };

    public DiscoveryControls(TextField host, TextField port, Label status) {
        this(host, port, status, UdpDiscovery::discoverServers);
    }

    DiscoveryControls(TextField host, TextField port, Label status,
                      Supplier<CompletableFuture<List<UdpDiscovery.Server>>> discover) {
        super(8);
        getStyleClass().add("discovery-controls");
        servers.setPromptText("Chọn server trong LAN");
        servers.setAccessibleText("Server tìm thấy trong mạng LAN");
        servers.setMaxWidth(Double.MAX_VALUE);
        servers.getStyleClass().add("discovery-picker");
        HBox.setHgrow(servers, Priority.ALWAYS);

        Button scan = new Button("Tìm lại");
        scan.getStyleClass().add("secondary-btn");
        getChildren().addAll(servers, scan);
        cooldown.setOnFinished(event -> scan.setDisable(false));
        sceneProperty().addListener((property, previous, scene) -> {
            if (previous != null) {
                previous.windowProperty().removeListener(windowChanged);
                windowChanged.changed(previous.windowProperty(), previous.getWindow(), null);
                dispose();
            }
            if (scene != null && !disposed) {
                scene.windowProperty().addListener(windowChanged);
                windowChanged.changed(scene.windowProperty(), null, scene.getWindow());
            }
        });

        servers.valueProperty().addListener((property, previous, selected) -> {
            if (!disposed && selected != null) {
                host.setText(selected.host());
                port.setText(Integer.toString(selected.port()));
            }
        });
        scan.setOnAction(event -> {
            if (disposed) {
                return;
            }
            scan.setDisable(true);
            status.setText("Đang tìm server trong mạng nội bộ...");
            discover.get().whenComplete((found, error) -> Platform.runLater(() -> {
                if (disposed) {
                    return;
                }
                cooldown.playFromStart();
                servers.getSelectionModel().clearSelection();
                servers.getItems().clear();
                if (error != null) {
                    status.setText("Không thể tìm server. Hãy kiểm tra cấu hình mạng hoặc nhập địa chỉ.");
                } else if (found.isEmpty()) {
                    status.setText("Chưa tìm thấy server. Bạn có thể thử lại hoặc nhập IP và cổng.");
                } else {
                    servers.getItems().setAll(found);
                    status.setText("Đã tìm thấy " + found.size() + " địa chỉ. Hãy chọn server để kết nối.");
                }
            }));
        });
        scan.fire();
    }

    public void dispose() {
        disposed = true;
        var scene = getScene();
        if (scene != null) {
            scene.windowProperty().removeListener(windowChanged);
            windowChanged.changed(scene.windowProperty(), scene.getWindow(), null);
        }
        cooldown.stop();
        setDisable(true);
    }
}