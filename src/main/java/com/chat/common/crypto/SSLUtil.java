package com.chat.common.crypto;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.Set;

public final class SSLUtil {
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int HANDSHAKE_TIMEOUT_MS = 5000;

    private SSLUtil() {
    }

    public static SSLContext createServerSSLContext(String keystorePath, String password) throws Exception {
        KeyStore keyStore = loadStore(keystorePath, password);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password.toCharArray());

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), null, new SecureRandom());
        return sslContext;
    }

    public static SSLContext createPinnedClientSSLContext() throws Exception {
        return createPinnedClientSSLContext(
                environmentOr("CHAT_TRUSTSTORE", "client-truststore.jks"),
                environmentOr("CHAT_TRUSTSTORE_PASSWORD", "changeme"));
    }

    /** Exactly pins approved server leaf certificates; works with discovery IPs and self-signed certificates. */
    public static SSLContext createPinnedClientSSLContext(String truststorePath, String password) throws Exception {
        KeyStore trustStore = loadStore(truststorePath, password);
        Set<X509Certificate> certificates = new HashSet<>();
        var aliases = trustStore.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (trustStore.isCertificateEntry(alias) && trustStore.getCertificate(alias) instanceof X509Certificate cert
                    && cert.getBasicConstraints() < 0) {
                certificates.add(cert);
            }
        }
        if (certificates.isEmpty()) {
            throw new CertificateException("The chat truststore must contain a trusted server leaf certificate");
        }

        X509TrustManager pinning = new X509TrustManager() {
            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return certificates.toArray(X509Certificate[]::new);
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("This trust manager verifies chat servers only");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0 || !certificates.contains(chain[0])) {
                    throw new CertificateException("Chat server certificate does not match a trusted pin");
                }
                chain[0].checkValidity();
            }
        };

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[]{pinning}, new SecureRandom());
        return sslContext;
    }

    /** Truststore-based context used by the load-test runner. */
    public static SSLContext createClientSSLContext(String truststorePath, String password) throws Exception {
        KeyStore trustStore = loadStore(truststorePath, password);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());
        return sslContext;
    }

    private static KeyStore loadStore(String path, String password) throws Exception {
        KeyStore store = KeyStore.getInstance("JKS");
        try (FileInputStream input = new FileInputStream(path)) {
            store.load(input, password.toCharArray());
        }
        return store;
    }

    private static String environmentOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    public static void connectAndHandshake(SSLSocket socket, String host, int port) throws IOException {
        socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        socket.startHandshake();
    }

    public static SSLSocket createSSLSocket(String host, int port, SSLContext context) throws IOException {
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            connectAndHandshake(socket, host, port);
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    public static SSLServerSocket createSSLServerSocket(int port, SSLContext context) throws IOException {
        return (SSLServerSocket) context.getServerSocketFactory().createServerSocket(port);
    }

    public static SSLServerSocket createSSLServerSocket(int port, int backlog, SSLContext context) throws IOException {
        return createSSLServerSocket(null, port, backlog, context);
    }

    public static SSLServerSocket createSSLServerSocket(
            String host,
            int port,
            int backlog,
            SSLContext context
    ) throws IOException {
        SSLServerSocket socket;
        if (host == null || host.isBlank() || "0.0.0.0".equals(host.trim()) || "::".equals(host.trim())) {
            socket = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(port, backlog);
        } else {
            InetAddress bindAddr = InetAddress.getByName(host.trim());
            socket = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(port, backlog, bindAddr);
        }
        try {
            socket.setReuseAddress(true);
            return socket;
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }
}
