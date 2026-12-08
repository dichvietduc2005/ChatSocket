package com.chat.client.controller;

import com.chat.client.network.UdpDiscovery;
import javafx.application.Platform;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DiscoveryControlsTest {
    private record View(TextField host, TextField port, Label status, DiscoveryControls controls) {
    }

    @BeforeAll
    static void startFx() {
        Platform.startup(() -> Platform.setImplicitExit(false));
    }

    @AfterAll
    static void stopFx() {
        Platform.exit();
    }

    @Test
    void requiresExplicitSelectionAndPopulatesDynamicPort() throws Exception {
        var result = new CompletableFuture<List<UdpDiscovery.Server>>();
        var view = createView(result);
        var endpoint = endpoint();
        result.complete(List.of(endpoint));
        onFx(() -> {
            @SuppressWarnings("unchecked")
            var picker = (ComboBox<UdpDiscovery.Server>) view.controls().getChildren().getFirst();
            assertNull(picker.getValue());
            assertEquals("localhost", view.host().getText());
            picker.getSelectionModel().select(endpoint);
            assertEquals(endpoint.host(), view.host().getText());
            assertEquals("18443", view.port().getText());
            view.controls().dispose();
            return null;
        });
    }

    @Test
    void ignoresLateDiscoveryResultAfterLeavingTheView() throws Exception {
        var result = new CompletableFuture<List<UdpDiscovery.Server>>();
        var view = createView(result);
        String status = onFx(() -> {
            view.controls().dispose();
            return view.status().getText();
        });
        result.complete(List.of(endpoint()));
        onFx(() -> {
            var picker = (ComboBox<?>) view.controls().getChildren().getFirst();
            assertTrue(picker.getItems().isEmpty());
            assertEquals(status, view.status().getText());
            assertEquals("localhost", view.host().getText());
            return null;
        });
    }

    private View createView(CompletableFuture<List<UdpDiscovery.Server>> results) throws Exception {
        return onFx(() -> {
            var host = new TextField("localhost");
            var port = new TextField("8889");
            var status = new Label();
            return new View(host, port, status, new DiscoveryControls(host, port, status, () -> results));
        });
    }

    private UdpDiscovery.Server endpoint() throws Exception {
        return new UdpDiscovery.Server((Inet4Address) InetAddress.getByName("127.0.0.1"), 18443);
    }

    private <T> T onFx(Callable<T> action) throws Exception {
        var result = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                result.complete(action.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(5, TimeUnit.SECONDS);
    }
}