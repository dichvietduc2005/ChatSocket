package com.chat.common.protocol;

/**
 * Các hằng số cấu hình mạng dùng chung.
 */
public class NetworkConstants {
    // Default Hosts
    public static final String DEFAULT_HOST = "0.0.0.0";
    public static final String DEFAULT_CLIENT_HOST = "localhost";

    // TCP Ports
    public static final int TCP_PORT = 8888;
    public static final int TCP_SSL_PORT = 8889;

    // HTTP & WebSocket Ports
    public static final int HTTP_FILE_PORT = 8080;
    public static final int WEBSOCKET_PORT = 8887;

    // UDP Ports
    public static final int UDP_DISCOVERY_PORT = 16001;
    public static final int UDP_BUZZ_PORT = 9998;

    // Multicast
    public static final String MULTICAST_ADDRESS = "230.0.0.1";
    public static final int MULTICAST_PORT = 9997;

    // gRPC
    public static final int GRPC_PORT = 50051;

    // Room & Queue Defaults (Lab 5.1)
    public static final String DEFAULT_ROOM = "general";
    public static final int MAX_ROOM_NAME_LENGTH = 64;
    public static final int CLIENT_SEND_QUEUE_CAPACITY = 100;

    // Discovery Messages
    public static final String DISCOVERY_MULTICAST_ADDRESS = "239.1.2.4";
    public static final String DISCOVERY_REQUEST = "DISCOVER chat";
    public static final String DISCOVERY_RESPONSE = "SERVICE chat";

    private NetworkConstants() {
        // Prevent instantiation
    }
}
