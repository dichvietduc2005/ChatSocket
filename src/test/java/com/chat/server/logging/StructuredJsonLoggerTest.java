package com.chat.server.logging;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredJsonLoggerTest {

    @TempDir
    Path tempDir;

    @Test
    void concurrentVirtualThreadsProduceValidMaskedJsonLines() throws Exception {
        Path logFile = tempDir.resolve("server-events.jsonl");
        try (StructuredJsonLogger logger = new StructuredJsonLogger(logFile, "VIRTUAL")) {
            try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new java.util.ArrayList<>();
                for (int t = 0; t < 40; t++) {
                    final int threadIdx = t;
                    futures.add(exec.submit(() -> {
                        for (int m = 0; m < 25; m++) {
                            logger.logEvent(
                                    "CHAT_MSG_OK",
                                    "conn-" + threadIdx,
                                    "192.168.1.99",
                                    120L + m,
                                    "msg_from_192.168.1.99"
                            );
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            }
        }

        List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
        assertEquals(1000, lines.size());
        for (String line : lines) {
            assertFalse(line.contains("192.168.1.99"), "Real IP leaked into JSON log: " + line);
            JsonObject obj = JsonParser.parseString(line).getAsJsonObject();
            assertTrue(obj.has("timestamp"));
            assertEquals("CHAT_MSG_OK", obj.get("event").getAsString());
            assertTrue(obj.has("connId"));
            assertEquals("192.168.x.x", obj.get("maskedIp").getAsString());
        }
    }
}
