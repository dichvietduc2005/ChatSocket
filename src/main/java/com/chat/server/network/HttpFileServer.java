package com.chat.server.network;

import com.chat.common.protocol.NetworkConstants;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

public class HttpFileServer implements AutoCloseable {
    private static final String UPLOAD_DIR = "server_files";
    private final String bindHost;
    private final String publicHost;
    private final int port;
    private HttpServer server;

    public HttpFileServer() {
        this(NetworkConstants.DEFAULT_HOST, NetworkConstants.HTTP_FILE_PORT);
    }

    public HttpFileServer(String host, int port) {
        String normalized = (host == null || host.isBlank()) ? NetworkConstants.DEFAULT_HOST : host.trim();
        this.bindHost = normalized;
        this.publicHost = (NetworkConstants.DEFAULT_HOST.equals(normalized) || "::".equals(normalized))
                ? NetworkConstants.DEFAULT_CLIENT_HOST
                : normalized;
        this.port = port > 0 ? port : NetworkConstants.HTTP_FILE_PORT;
    }

    public void start() throws IOException {
        Files.createDirectories(Path.of(UPLOAD_DIR));
        InetSocketAddress bindAddress = (NetworkConstants.DEFAULT_HOST.equals(bindHost) || "::".equals(bindHost))
                ? new InetSocketAddress(port)
                : new InetSocketAddress(bindHost, port);
        server = HttpServer.create(bindAddress, 0);
        server.createContext("/upload", new UploadHandler(publicHost, port));
        server.createContext("/files/", new StaticFileHandler());
        server.start();
        System.out.println("HTTP File Server started on " + bindHost + ":" + port);
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    static class UploadHandler implements HttpHandler {
        private final String host;
        private final int port;

        UploadHandler(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                try {
                    String originalName = exchange.getRequestHeaders().getFirst("X-File-Name");
                    if (originalName == null) originalName = "unknown_file";

                    String safeName = originalName.replaceAll("[^a-zA-Z0-9.\\-_]", "_");
                    String fileName = UUID.randomUUID().toString().substring(0, 8) + "_" + safeName;
                    Path destination = Paths.get(UPLOAD_DIR, fileName);

                    try (InputStream is = exchange.getRequestBody()) {
                        Files.copy(is, destination, StandardCopyOption.REPLACE_EXISTING);
                    }

                    String fileUrl = "http://" + host + ":" + port + "/files/" + fileName;
                    byte[] response = fileUrl.getBytes(StandardCharsets.UTF_8);

                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                    System.out.println("[HttpServer] File uploaded: " + fileName);
                } catch (Exception e) {
                    e.printStackTrace();
                    exchange.sendResponseHeaders(500, -1);
                }
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    static class StaticFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String requestPath = exchange.getRequestURI().getPath();
            String fileName = requestPath.substring(requestPath.indexOf("/files/") + 7);
            File file = new File(UPLOAD_DIR, fileName);

            if (file.exists() && !file.isDirectory()) {
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
                String contentType = Files.probeContentType(file.toPath());
                if (contentType == null) contentType = "application/octet-stream";
                exchange.getResponseHeaders().set("Content-Type", contentType);

                exchange.sendResponseHeaders(200, file.length());
                try (OutputStream os = exchange.getResponseBody()) {
                    Files.copy(file.toPath(), os);
                }
            } else {
                byte[] response = "File not found".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(404, response.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(response);
                }
            }
        }
    }
}
