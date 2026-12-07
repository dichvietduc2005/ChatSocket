package com.chat.loadtest;

import com.chat.common.crypto.SSLUtil;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Concurrent TCP/SSL load generator supporting 100 - 2,000+ simultaneous ChatSocket clients.
 */
public final class LoadTestRunner {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static void main(String[] args) throws Exception {
        LoadTestConfig config = LoadTestConfig.fromArgs(args);
        LoadTestResult result = runLoadTest(config);

        if (config.serverMetricsPath() != null && Files.exists(config.serverMetricsPath())) {
            String metricsJson = Files.readString(config.serverMetricsPath(), StandardCharsets.UTF_8);
            ServerMetricsSampler.Summary summary = GSON.fromJson(metricsJson, ServerMetricsSampler.Summary.class);
            result.attachServerMetrics(summary);
        }

        if (config.jsonOutPath() != null) {
            writeResultJson(config.jsonOutPath(), result);
        }

        printConsoleSummary(result);
    }

    public static LoadTestResult runLoadTest(LoadTestConfig config) throws Exception {
        SSLContext sslContext = SSLUtil.createClientSSLContext(config.truststorePath(), config.truststorePassword());
        int totalClients = config.clients();
        int messagesPerClient = config.messagesPerClient();
        long expectedTotalMessages = (long) totalClients * messagesPerClient;

        AtomicInteger connectedClients = new AtomicInteger(0);
        AtomicInteger completedClients = new AtomicInteger(0);
        AtomicInteger failedClients = new AtomicInteger(0);
        AtomicLong totalSent = new AtomicLong(0);
        AtomicLong totalAcked = new AtomicLong(0);
        AtomicLong firstMsgSentNano = new AtomicLong(Long.MAX_VALUE);
        AtomicLong lastMsgAckNano = new AtomicLong(0L);
        ConcurrentLinkedQueue<Long> rttSamples = new ConcurrentLinkedQueue<>();
        ConcurrentHashMap<String, LongAdder> errorCounters = new ConcurrentHashMap<>();

        // Ramp-up connections smoothly (1.5 ms/client) below Windows SOMAXCONN=200 while synchronizing Phase 2 chat
        long totalPaceNanos = totalClients > 1 ? (totalClients - 1L) * 1_500_000L : 0L;
        long testStartNano = System.nanoTime();
        long chatStartNano = testStartNano + totalPaceNanos;
        long sessionEndNano = chatStartNano + TimeUnit.MILLISECONDS.toNanos(config.holdMs());

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(totalClients);
            for (int i = 0; i < totalClients; i++) {
                final int clientIdx = i;
                final long startDelayNanos = totalClients > 1
                        ? (totalPaceNanos * clientIdx) / (totalClients - 1)
                        : 0L;
                futures.add(pool.submit(() -> runSingleClient(
                        clientIdx,
                        config,
                        sslContext,
                        startDelayNanos,
                        chatStartNano,
                        sessionEndNano,
                        connectedClients,
                        completedClients,
                        failedClients,
                        totalSent,
                        totalAcked,
                        firstMsgSentNano,
                        lastMsgAckNano,
                        rttSamples,
                        errorCounters
                )));
            }

            for (Future<?> future : futures) {
                future.get();
            }
        }

        long durationMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - testStartNano));
        long[] rttArray = rttSamples.stream().mapToLong(Long::longValue).toArray();
        LatencyStats latencyStats = LatencyStats.fromNanos(rttArray);

        long acked = totalAcked.get();
        long failedMsgs = Math.max(0L, expectedTotalMessages - acked);
        double clientErrPct = (failedClients.get() * 100.0) / totalClients;
        double opErrPct = expectedTotalMessages > 0 ? (failedMsgs * 100.0) / expectedTotalMessages : 0.0;
        double throughput = 0.0;
        if (acked > 0 && lastMsgAckNano.get() > firstMsgSentNano.get()) {
            double activeWindowSec = Math.max(0.001, (lastMsgAckNano.get() - firstMsgSentNano.get()) / 1_000_000_000.0);
            throughput = acked / activeWindowSec;
        }

        Map<String, Long> breakdown = new LinkedHashMap<>();
        errorCounters.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> breakdown.put(e.getKey(), e.getValue().sum()));

        return new LoadTestResult(
                config.executorLabel(),
                IpMasker.maskIp(config.host()),
                config.port(),
                totalClients,
                messagesPerClient,
                expectedTotalMessages,
                config.holdMs(),
                config.readTimeoutMs(),
                Instant.now().toString(),
                connectedClients.get(),
                completedClients.get(),
                failedClients.get(),
                clientErrPct,
                totalSent.get(),
                acked,
                failedMsgs,
                opErrPct,
                durationMs,
                throughput,
                latencyStats,
                breakdown
        );
    }

    private static void runSingleClient(
            int clientIdx,
            LoadTestConfig config,
            SSLContext sslContext,
            long startDelayNanos,
            long chatStartNano,
            long sessionEndNano,
            AtomicInteger connectedClients,
            AtomicInteger completedClients,
            AtomicInteger failedClients,
            AtomicLong totalSent,
            AtomicLong totalAcked,
            AtomicLong firstMsgSentNano,
            AtomicLong lastMsgAckNano,
            ConcurrentLinkedQueue<Long> rttSamples,
            ConcurrentHashMap<String, LongAdder> errorCounters
    ) {
        String username = "lt-client-" + clientIdx;
        String stage = "CONNECT";
        Socket rawSocket = null;
        SSLSocket sslSocket = null;
        try {
            if (startDelayNanos > 0L) {
                TimeUnit.NANOSECONDS.sleep(startDelayNanos);
            }

            rawSocket = new Socket();
            rawSocket.setTcpNoDelay(true);
            rawSocket.connect(new InetSocketAddress(config.host(), config.port()), config.connectTimeoutMs());
            rawSocket.setSoTimeout(config.readTimeoutMs());

            stage = "HANDSHAKE";
            sslSocket = (SSLSocket) sslContext.getSocketFactory()
                    .createSocket(rawSocket, config.host(), config.port(), true);
            sslSocket.setSoTimeout(config.readTimeoutMs());
            sslSocket.startHandshake();
            connectedClients.incrementAndGet();

            ObjectOutputStream out = new ObjectOutputStream(new BufferedOutputStream(sslSocket.getOutputStream()));
            out.flush();
            ObjectInputStream in = new ObjectInputStream(new BufferedInputStream(sslSocket.getInputStream()));

            stage = "LOGIN";
            out.writeObject(new ChatMessage(OpCode.LOGIN, username, "loadtest"));
            out.flush();

            ChatMessage loginAck = readUntilOpCode(in, OpCode.SUCCESS, null);
            if (loginAck == null) {
                throw new EOFException("Server closed stream before LOGIN ack");
            }

            // Phase 1 sync: wait for all clients to finish TLS handshake + LOGIN before Phase 2 concurrent chat
            long waitBeforeChatNanos = (chatStartNano + TimeUnit.MILLISECONDS.toNanos(clientIdx % 200L)) - System.nanoTime();
            if (waitBeforeChatNanos > 0L) {
                TimeUnit.NANOSECONDS.sleep(waitBeforeChatNanos);
            }

            stage = "CHAT";
            for (int m = 0; m < config.messagesPerClient(); m++) {
                String expectedContent = "PROBE|" + clientIdx + "|" + m;
                long t0 = System.nanoTime();
                firstMsgSentNano.accumulateAndGet(t0, Math::min);
                out.writeObject(new ChatMessage(OpCode.CHAT_MSG, username, username, expectedContent));
                out.flush();
                totalSent.incrementAndGet();

                ChatMessage reply = readUntilOpCode(in, OpCode.CHAT_MSG, expectedContent);
                if (reply == null) {
                    throw new EOFException("Missing echo reply");
                }
                long t1 = System.nanoTime();
                lastMsgAckNano.accumulateAndGet(t1, Math::max);
                rttSamples.add(t1 - t0);
                totalAcked.incrementAndGet();

                if (config.intervalMs() > 0L && m < config.messagesPerClient() - 1) {
                    Thread.sleep(config.intervalMs());
                }
            }

            long remainingNanos = sessionEndNano - System.nanoTime();
            if (remainingNanos > 0L) {
                TimeUnit.NANOSECONDS.sleep(remainingNanos);
            }

            stage = "LOGOUT";
            out.writeObject(new ChatMessage(OpCode.LOGOUT, username, "bye"));
            out.flush();
            completedClients.incrementAndGet();
        } catch (Exception e) {
            failedClients.incrementAndGet();
            String errorKey = classifyError(stage, e);
            errorCounters.computeIfAbsent(errorKey, k -> new LongAdder()).increment();
        } finally {
            closeQuietly(sslSocket);
            closeQuietly(rawSocket);
        }
    }

    private static ChatMessage readUntilOpCode(ObjectInputStream in, OpCode expectedOp, String expectedContent)
            throws IOException, ClassNotFoundException {
        while (true) {
            Object obj = in.readObject();
            if (obj instanceof ChatMessage msg) {
                if (msg.getOpCode() == expectedOp
                        && (expectedContent == null || expectedContent.equals(msg.getContent()))) {
                    return msg;
                }
            }
        }
    }

    private static String classifyError(String stage, Throwable e) {
        if (e instanceof SocketTimeoutException) {
            return stage + "_TIMEOUT";
        }
        if (e instanceof EOFException) {
            return stage + "_EOF";
        }
        if (e instanceof SSLException) {
            return stage + "_SSL_ERROR";
        }
        if (e instanceof SocketException) {
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (msg.contains("refused")) {
                return "CONNECT_REFUSED";
            }
            if (msg.contains("reset")) {
                return stage + "_CONNECTION_RESET";
            }
            return stage + "_SOCKET_ERROR";
        }
        return stage + "_" + e.getClass().getSimpleName();
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null && !socket.isClosed()) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static void writeResultJson(Path path, Object payload) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, GSON.toJson(payload), StandardCharsets.UTF_8);
    }

    public static void printConsoleSummary(LoadTestResult r) {
        System.out.printf(
                "[LoadTest] executor=%s | clients=%d (ok=%d, fail=%d, clientErr=%.2f%%) | msgs=%d/%d (opErr=%.2f%%) | "
                        + "throughput=%.1f msg/s | p50=%.2fms p95=%.2fms p99=%.2fms | "
                        + "srvCPU(avg/peak)=%.1f%%/%.1f%% | srvHeap(avg/peak)=%.1f/%.1f MB | srvThreadsPeak=%d%n",
                r.getExecutorLabel(),
                r.getTargetClients(),
                r.getCompletedClients(),
                r.getFailedClients(),
                r.getClientErrorRatePct(),
                r.getTotalMessagesAcked(),
                r.getExpectedTotalMessages(),
                r.getOverallOperationErrorRatePct(),
                r.getThroughputMsgPerSec(),
                r.getP50Ms(),
                r.getP95Ms(),
                r.getP99Ms(),
                r.getServerCpuAvgPct(),
                r.getServerCpuPeakPct(),
                r.getServerHeapAvgMb(),
                r.getServerHeapPeakMb(),
                r.getServerPlatformThreadsPeak()
        );
    }
}
