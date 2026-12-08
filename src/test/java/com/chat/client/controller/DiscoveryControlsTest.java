package com.chat.client.controller;

import com.chat.client.ClientMain;
import com.chat.client.network.UdpDiscovery;
import com.chat.client.ui.ChatMessageCell;
import com.chat.client.ui.ChatStyles;
import com.chat.client.ui.ConversationItem;
import com.chat.client.ui.ConversationItem.Kind;
import com.chat.client.ui.ConversationListCell;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.List;
import java.util.Map;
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

    @Test
    void customListCellsRenderItemsAndClearWhenEmpty() throws Exception {
        onFx(() -> {
            var messageCell = new ChatMessageCell("Thinh", img -> {}, url -> {});
            var updateMsg = ChatMessageCell.class.getDeclaredMethod("updateItem", ChatMessage.class, boolean.class);
            updateMsg.setAccessible(true);

            updateMsg.invoke(messageCell, new ChatMessage(OpCode.CHAT_GROUP, "Alice", "Xin chào"), false);
            assertNotNull(messageCell.getGraphic());
            updateMsg.invoke(messageCell, new ChatMessage(OpCode.CHAT_MSG, "Thinh", "Alice", "Tin riêng"), false);
            assertNotNull(messageCell.getGraphic());
            updateMsg.invoke(messageCell, new ChatMessage(OpCode.JOIN_ROOM, "Server", "dev", "JOINED dev"), false);
            assertNotNull(messageCell.getGraphic());
            updateMsg.invoke(messageCell, new ChatMessage(OpCode.ERROR, "Server", "Lỗi phòng"), false);
            assertNotNull(messageCell.getGraphic());
            updateMsg.invoke(messageCell, new ChatMessage(OpCode.ADMIN_NOTIFICATION, "ADMIN", "Khẩn cấp"), false);
            assertNotNull(messageCell.getGraphic());
            updateMsg.invoke(messageCell, null, true);
            assertNull(messageCell.getGraphic());

            var convCell = new ConversationListCell();
            var updateConv = ConversationListCell.class.getDeclaredMethod("updateItem", ConversationItem.class, boolean.class);
            updateConv.setAccessible(true);

            updateConv.invoke(convCell, new ConversationItem("__ROOM__", Kind.ROOM, "#general", "Nhóm", true, false, 2), false);
            assertNotNull(convCell.getGraphic());
            updateConv.invoke(convCell, new ConversationItem("Alice", Kind.USER, "Alice", "Online", true, false, 0), false);
            assertNotNull(convCell.getGraphic());
            updateConv.invoke(convCell, null, true);
            assertNull(convCell.getGraphic());
            return null;
        });
    }

    @Test
    void fxmlViewsAndThemeStylesheetLoadCleanly() throws Exception {
        onFx(() -> {
            FXMLLoader connectLoader = new FXMLLoader(getClass().getResource("/com/chat/client/view/connect_view.fxml"));
            Parent connectRoot = connectLoader.load();
            assertNotNull(connectRoot);
            assertNotNull(connectLoader.getController());
            Scene connectScene = new Scene(connectRoot);
            ChatStyles.apply(connectScene);
            assertTrue(connectScene.getStylesheets().contains(ChatStyles.stylesheetUrl()));

            FXMLLoader chatLoader = new FXMLLoader(getClass().getResource("/com/chat/client/view/chat_view.fxml"));
            Parent chatRoot = chatLoader.load();
            assertNotNull(chatRoot);
            assertNotNull(chatLoader.getController());
            Scene chatScene = new Scene(chatRoot);
            ChatStyles.apply(chatScene);
            assertTrue(chatScene.getStylesheets().contains(ChatStyles.stylesheetUrl()));
            return null;
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void sidebarRebuildAndSelectionDoNotRecurse() throws Exception {
        ClientMain app = onFx(() -> {
            ClientMain instance = new ClientMain();

            var usernameField = ClientMain.class.getDeclaredField("username");
            usernameField.setAccessible(true);
            usernameField.set(instance, "Thinh");

            var conversationsField = ClientMain.class.getDeclaredField("conversations");
            conversationsField.setAccessible(true);
            var conversations = (Map<String, ObservableList<ChatMessage>>) conversationsField.get(instance);
            conversations.put("__ROOM__", FXCollections.observableArrayList());
            conversations.put("__ADMIN__", FXCollections.observableArrayList());

            var buildSidebar = ClientMain.class.getDeclaredMethod("buildSidebar");
            buildSidebar.setAccessible(true);
            buildSidebar.invoke(instance);

            var buildMainChatPane = ClientMain.class.getDeclaredMethod("buildMainChatPane", Stage.class);
            buildMainChatPane.setAccessible(true);
            buildMainChatPane.invoke(instance, new Object[]{null});

            var rebuildSidebarItems = ClientMain.class.getDeclaredMethod("rebuildSidebarItems");
            rebuildSidebarItems.setAccessible(true);
            rebuildSidebarItems.invoke(instance);

            var conversationListField = ClientMain.class.getDeclaredField("conversationList");
            conversationListField.setAccessible(true);
            var conversationList = (ListView<ConversationItem>) conversationListField.get(instance);

            ConversationItem selected = conversationList.getSelectionModel().getSelectedItem();
            assertNotNull(selected);
            assertEquals("__ROOM__", selected.key());

            var onConversationSelected = ClientMain.class.getDeclaredMethod("onConversationSelected", ConversationItem.class);
            onConversationSelected.setAccessible(true);
            onConversationSelected.invoke(instance, selected);

            var addMessage = ClientMain.class.getDeclaredMethod("addMessageToConversation", String.class, ChatMessage.class);
            addMessage.setAccessible(true);
            addMessage.invoke(instance, "__ADMIN__", new ChatMessage(OpCode.ADMIN_NOTIFICATION, "ADMIN", "Test"));

            conversationList.getSelectionModel().select(1);
            return instance;
        });

        onFx(() -> {
            var currentKeyField = ClientMain.class.getDeclaredField("currentKey");
            currentKeyField.setAccessible(true);
            assertEquals("__ADMIN__", currentKeyField.get(app));

            var unreadCountsField = ClientMain.class.getDeclaredField("unreadCounts");
            unreadCountsField.setAccessible(true);
            var unreadCounts = (Map<String, Integer>) unreadCountsField.get(app);
            assertEquals(0, unreadCounts.get("__ADMIN__"));

            var conversationListField = ClientMain.class.getDeclaredField("conversationList");
            conversationListField.setAccessible(true);
            var conversationList = (ListView<ConversationItem>) conversationListField.get(app);
            ConversationItem selected = conversationList.getSelectionModel().getSelectedItem();
            assertNotNull(selected);
            assertEquals("__ADMIN__", selected.key());
            assertEquals(0, selected.unreadCount());

            var searchFieldRef = ClientMain.class.getDeclaredField("searchField");
            searchFieldRef.setAccessible(true);
            ((TextField) searchFieldRef.get(app)).setText("nobody");

            var rebuildSidebarItems = ClientMain.class.getDeclaredMethod("rebuildSidebarItems");
            rebuildSidebarItems.setAccessible(true);
            rebuildSidebarItems.invoke(app);
            return null;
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