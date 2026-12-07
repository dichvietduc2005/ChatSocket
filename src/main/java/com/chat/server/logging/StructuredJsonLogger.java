package com.chat.server.logging;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous, non-blocking JSON-Lines (JSONL) logger that masks real IP addresses and sensitive text.
 */
public final class StructuredJsonLogger implements AutoCloseable {

    private static final int DEFAULT_QUEUE_CAPACITY = 65_536;
    private static final String POISON_PILL = "__CLOSE_LOGGER__";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path outputFile;
    private final String executorLabel;
    private final BlockingQueue<String> queue;
    private final AtomicLong droppedEvents = new AtomicLong(0);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread writerThread;

    public StructuredJsonLogger(Path outputFile, String executorLabel) throws IOException {
        this.outputFile = outputFile;
        this.executorLabel = executorLabel == null ? "UNKNOWN" : executorLabel;
        this.queue = new LinkedBlockingQueue<>(DEFAULT_QUEUE_CAPACITY);

        Path parent = outputFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        BufferedWriter writer = Files.newBufferedWriter(
                outputFile,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );

        this.writerThread = new Thread(() -> drainLoop(writer), "json-logger-writer");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    public void logEvent(String event, String connId, String rawIp, long processingMicros, String detail) {
        if (closed.get()) {
            return;
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("timestamp", Instant.now().toString());
        record.put("event", event == null ? "EVENT" : event);
        record.put("connId", connId == null ? "server" : connId);
        record.put("maskedIp", IpMasker.maskIp(rawIp));
        record.put("executor", executorLabel);
        record.put("processingMicros", Math.max(0L, processingMicros));
        if (detail != null && !detail.isBlank()) {
            record.put("detail", IpMasker.maskSensitiveText(detail));
        }

        if (!queue.offer(GSON.toJson(record))) {
            droppedEvents.incrementAndGet();
        }
    }

    public void logMetricsSnapshot(double cpuPct, double heapMb, int platformThreads, int activeConnections) {
        if (closed.get()) {
            return;
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("timestamp", Instant.now().toString());
        record.put("event", "METRICS_SNAPSHOT");
        record.put("connId", "server");
        record.put("maskedIp", "0.0.x.x");
        record.put("executor", executorLabel);
        record.put("cpuPct", round2(cpuPct));
        record.put("heapMb", round2(heapMb));
        record.put("platformThreads", Math.max(0, platformThreads));
        record.put("activeConnections", Math.max(0, activeConnections));

        if (!queue.offer(GSON.toJson(record))) {
            droppedEvents.incrementAndGet();
        }
    }

    public long getDroppedEvents() {
        return droppedEvents.get();
    }

    public Path getOutputFile() {
        return outputFile;
    }

    private void drainLoop(BufferedWriter writer) {
        try (writer) {
            while (true) {
                String line = queue.take();
                if (POISON_PILL.equals(line)) {
                    String remaining;
                    while ((remaining = queue.poll()) != null) {
                        if (!POISON_PILL.equals(remaining)) {
                            writer.write(remaining);
                            writer.newLine();
                        }
                    }
                    writer.flush();
                    break;
                }
                writer.write(line);
                writer.newLine();
                if (queue.isEmpty()) {
                    writer.flush();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            System.err.println("[StructuredJsonLogger] Failed writing JSON log: " + IpMasker.maskSensitiveText(e.getMessage()));
        }
    }

    private static double round2(double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            while (!queue.offer(POISON_PILL)) {
                queue.poll();
            }
            try {
                writerThread.join(5000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
