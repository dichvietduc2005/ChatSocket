package com.chat.client.network;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.crypto.SSLUtil;

import javafx.application.Platform;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;

import javax.net.ssl.SSLSocket;
import java.awt.Toolkit;
import java.io.*;
import java.net.*;
import java.util.function.Consumer;

public class TcpClient {
    private static final int UDP_BUZZ_PORT = NetworkConstants.UDP_BUZZ_PORT;

    private volatile SSLSocket socket;
    private ObjectOutputStream out;
    private ObjectInputStream in;
    private volatile boolean closed;
    private volatile Consumer<ChatMessage> onMessageReceived;

    private volatile DatagramSocket buzzSocket;
    private final MulticastAdminListener adminListener = new MulticastAdminListener();
    private Stage primaryStage;

    /** Establishes pinned TLS before any application bytes are sent. */
    public void connect(String serverIP, int port, String username) throws Exception {
        var sslContext = SSLUtil.createPinnedClientSSLContext();
        SSLSocket pending = (SSLSocket) sslContext.getSocketFactory().createSocket();
        synchronized (this) {
            if (closed || socket != null) {
                pending.close();
                throw new IOException("Chat connection is closed or already established");
            }
            socket = pending;
        }

        try {
            SSLUtil.connectAndHandshake(pending, serverIP, port);
            in = new ObjectInputStream(pending.getInputStream());
            out = new ObjectOutputStream(pending.getOutputStream());
            out.writeObject(new ChatMessage(OpCode.LOGIN, username, "Xin chao Server"));
            out.flush();
            pending.setSoTimeout(0);
        } catch (Exception e) {
            closeConnection();
            throw e;
        }
    }

    public void startReceiving() {
        Thread.ofVirtual().name("chat-client-reader").start(this::listenForMessages);
    }

    public void sendMessage(ChatMessage message) {
        try {
            if (!closed && out != null) {
                out.writeObject(message);
                out.flush();
            }
        } catch (IOException e) {
            System.err.println("Could not send chat message: " + e.getMessage());
        }
    }

    public void setOnMessageReceived(Consumer<ChatMessage> listener) {
        this.onMessageReceived = listener;
    }

    private void listenForMessages() {
        try {
            while (!closed) {
                if (in.readObject() instanceof ChatMessage message) {
                    Platform.runLater(() -> {
                        var callback = onMessageReceived;
                        if (!closed && callback != null) {
                            callback.accept(message);
                        }
                    });
                }
            }
        } catch (IOException | ClassNotFoundException e) {
            if (!closed) {
                System.err.println("Disconnected from chat server: " + e.getMessage());
            }
        } finally {
            closeConnection();
        }
    }

    public synchronized void closeConnection() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException e) {
            System.err.println("Could not close chat socket: " + e.getMessage());
        } finally {
            stopBuzzListener();
            adminListener.close();
        }
    }

    // ================== 2. UDP BUZZ (CỦA THỊNH - GIỮ NGUYÊN) ==================
    // (Mình đã sửa lại một chút để nó chạy độc lập không phụ thuộc
    // NetworkConstants)

    public synchronized void initBuzzListener(Stage stage) {
        if (closed) {
            return;
        }
        this.primaryStage = stage;
        try {
            buzzSocket = new DatagramSocket(UDP_BUZZ_PORT);
            new Thread(this::listenForBuzz).start();
        } catch (SocketException e) {
            System.err.println("⚠ Không thể khởi động Buzz Listener: Port " + UDP_BUZZ_PORT + " đã bị chiếm.");
            System.err.println("  (Bạn vẫn có thể chat, nhưng sẽ không nhận được hiệu ứng rung nếu có người Buzz bạn)");
        }
    }

    private void listenForBuzz() {
        byte[] buffer = new byte[1024];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        while (buzzSocket != null && !buzzSocket.isClosed()) {
            try {
                buzzSocket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength()).trim();
                if ("BUZZ".equals(msg)) {
                    Platform.runLater(() -> vibrateWindow(primaryStage));
                    playBuzzSound();
                }
            } catch (IOException e) {
            }
        }
    }

    public void sendBuzz(String targetIP) {
        try (DatagramSocket socket = new DatagramSocket()) {
            byte[] data = "BUZZ".getBytes();
            DatagramPacket packet = new DatagramPacket(data, data.length, InetAddress.getByName(targetIP),
                    UDP_BUZZ_PORT);
            socket.send(packet);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void vibrateWindow(Stage stage) {
        if (stage == null)
            return;
        double originalX = stage.getX();
        double originalY = stage.getY();

        new Thread(() -> {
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
                e.printStackTrace();
            }
        }).start();
        System.out.println(">>> BUZZZZ !!!! Rung man hinh!");
    }

    private void playBuzzSound() {
        try {
            Toolkit.getDefaultToolkit().beep();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void stopBuzzListener() {
        if (buzzSocket != null)
            buzzSocket.close();
    }

    // ================== 3. MULTICAST ==================
    public synchronized void startMulticastListener(TextArea notificationArea) {
        if (closed) {
            return;
        }
        try {
            adminListener.start(Platform::runLater, message -> {
                if (notificationArea == null) {
                    System.out.println("🔔 ADMIN: " + message.getContent());
                } else {
                    notificationArea.appendText("🔔 ADMIN: " + message.getContent() + "\n");
                }
            });
        } catch (IOException e) {
            System.err.println("Failed to start Multicast Admin Listener: " + e.getMessage());
        }
    }

}
