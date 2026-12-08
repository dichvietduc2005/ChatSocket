package com.chat.client.network;

import com.chat.common.crypto.SSLUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TlsIdentityIntegrationTest {
    @Test
    @Timeout(20)
    void pinnedIdentityAcceptsTrustedLeafAndRejectsAnUnrelatedCertificate(@TempDir Path dir) throws Exception {
        Path otherStore = dir.resolve("other-server.jks");
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        var keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
        var generate = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "untrusted", "-keyalg", "RSA",
                "-keystore", otherStore.toString(), "-storepass", "changeme", "-keypass", "changeme",
                "-dname", "CN=Untrusted test peer", "-noprompt").redirectErrorStream(true).start();
        try (var output = generate.getInputStream()) {
            byte[] log = output.readAllBytes();
            assertEquals(0, generate.waitFor(), new String(log, StandardCharsets.UTF_8));
        }

        var client = SSLUtil.createPinnedClientSSLContext("client-truststore.jks", "changeme");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String store : new String[]{"server.jks", otherStore.toString()}) {
                var server = SSLUtil.createServerSSLContext(store, "changeme");
                try (var listener = SSLUtil.createSSLServerSocket(0, server)) {
                    listener.setSoTimeout(5000);
                    var handshake = workers.submit(() -> {
                        try (SSLSocket peer = (SSLSocket) listener.accept()) {
                            peer.setSoTimeout(5000);
                            peer.startHandshake();
                            return true;
                        } catch (IOException e) {
                            return false;
                        }
                    });
                    if (store.equals("server.jks")) {
                        try (var peer = SSLUtil.createSSLSocket("127.0.0.1", listener.getLocalPort(), client)) {
                            assertTrue(peer.getSession().isValid());
                        }
                        assertTrue(handshake.get(6, TimeUnit.SECONDS));
                    } else {
                        assertThrows(SSLHandshakeException.class,
                                () -> SSLUtil.createSSLSocket("127.0.0.1", listener.getLocalPort(), client));
                        assertFalse(handshake.get(6, TimeUnit.SECONDS));
                    }
                }
            }
        }
    }

    @Test
    @Timeout(10)
    void cancellingClientClosesThePendingTlsHandshake() throws Exception {
        var client = new TcpClient();
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setSoTimeout(5000);
            var connection = workers.submit(() -> {
                client.connect("127.0.0.1", server.getLocalPort(), "Cancelled");
                return null;
            });
            try (var stalled = server.accept()) {
                assertTrue(stalled.isConnected());
                client.closeConnection();
                var error = assertThrows(ExecutionException.class, () -> connection.get(2, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, error.getCause());
            }
        } finally {
            client.closeConnection();
        }
    }
}