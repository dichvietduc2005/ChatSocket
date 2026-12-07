# ChatSocket Load Test & Virtual Threads Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a concurrent TCP/SSL load-testing suite (`100` / `500` / `1,000` / `2,000` clients) with masked-IP structured JSON logging (`KAN-211`), and run an apples-to-apples Before/After benchmark comparing `FixedThreadPool(100)` vs Java 21 `Executors.newVirtualThreadPerTaskExecutor()` (`KAN-212`) while keeping existing server diffs minimal to avoid merge conflicts.

**Architecture:** Isolate server resource measurement from load generation by launching `ServerMain` in a dedicated child JVM (`--executor fixed|virtual --load-test --disable-email --stop-on-stdin-eof`) and driving SSL/TLS traffic from `LoadTestRunner` in the coordinator JVM. Replace `synchronized` around blocking socket writes with `ReentrantLock` (avoiding JDK 21 virtual-thread carrier pinning per JEP 444/491), move `SSLSocket.startHandshake()` off the accept loop onto worker threads, and log masked-IP JSONL events asynchronously via a bounded queue.

**Tech Stack:** Java 21 LTS, Maven 3.9+, Gson 2.10.1, JUnit Jupiter 5.10.2, `java.lang.management` MXBeans (`OperatingSystemMXBean`, `MemoryMXBean`, `ThreadMXBean`), JSSE `SSLServerSocket`/`SSLSocket`.

**Spec:** `docs/superpowers/specs/2026-12-07-kan-211-212-loadtest-virtual-threads-design.md`

## Global Constraints

- Target JDK 21 (`<maven.compiler.source>21</maven.compiler.source>` and `<maven.compiler.target>21</maven.compiler.target>`) and JUnit Jupiter `5.10.2` with `maven-surefire-plugin` `3.2.5`.
- Never hardcode host/port/executor; read CLI flags and environment variables per Appendix PL.1.2.
- Mask all real IPs (`IpMasker.maskIp`: IPv4 -> `a.b.x.x`, IPv6 -> truncated `:x:x`) and sensitive emails in every JSON log and report file; zero real IPs allowed in `docs/benchmarks/` or `logs/`.
- Sanitize all numeric fields (`Double.isFinite(v) && v >= 0.0`) before Gson serialization so `JsonWriter.value(Number)` never throws `IllegalArgumentException` on `NaN`/`Infinity`.
- Do not modify `OpCode.java`, `server.jks`, `client-truststore.jks`, or JavaFX UI controllers (`KAN-207..210` territory); keep `ServerHandler` and `ServerManager` public signatures backward-compatible.
- Never invoke `EmailService` when `--load-test` or `--disable-email` is active, and never copy SMTP credentials into docs or logs.

## Review Focus

- Empty or zero-sample latency input (`long[0]`): `LatencyStats.fromNanos` must return finite `0.0` values across all fields, never `NaN`/`Infinity` or `ArrayIndexOutOfBoundsException`.
- Uninitialized `OperatingSystemMXBean.getProcessCpuLoad()` returning `-1.0`: `ServerMetricsSampler` must filter negative values and report `>= 0.0` finite averages/peaks.
- IPv4/IPv6 with leading slash and port (`"/127.0.0.1:54321"`, `"[fe80::1]:8889"`) or free-form exception strings with embedded IPs/emails: `IpMasker` must strip/mask all occurrences without throwing on `null` or empty strings.
- Windows `Process` termination: `BenchmarkComparisonRunner` must shut down child `ServerMain` via `--stop-on-stdin-eof` (closing stdin pipe) so `StructuredJsonLogger` and `ServerMetricsSampler` flush cleanly to disk before exit.
- `ObjectOutputStream` / `ObjectInputStream` stream header ordering & reference cache: both server and client must create and `flush()` `ObjectOutputStream` before `ObjectInputStream`, and server must periodically call `out.reset()` under `ReentrantLock` to avoid heap retention.

---

### Task 1: Upgrade Build Configuration (`pom.xml`) and `.gitignore`

**Files:**
- Modify: `pom.xml:10-19,21-87,97-136`
- Modify: `.gitignore:40-47`

**Interfaces:**
- Produces: Java 21 compilation target, JUnit 5 test execution via `mvn test`.

- [x] **Step 1: Verify existing baseline compiles** — `mvn test-compile` passed before edits.
- [ ] **Step 2: Update `pom.xml` to Java 21, add JUnit Jupiter `5.10.2` and `maven-surefire-plugin` `3.2.5`**
  - Update `<maven.compiler.source>21</maven.compiler.source>` and `<maven.compiler.target>21</maven.compiler.target>` in `<properties>` and `<maven-compiler-plugin>`.
  - Add `<dependency>` `org.junit.jupiter:junit-jupiter:5.10.2` (`test` scope).
  - Add `org.apache.maven.plugins:maven-surefire-plugin:3.2.5` to `<build><plugins>`.
- [ ] **Step 3: Append `logs/` to `.gitignore`** so raw load-test dumps stay untracked while curated artifacts live under `docs/benchmarks/`.
- [ ] **Step 4: Run `mvn test-compile`** — Expected: `BUILD SUCCESS`.

---

### Task 2: TDD IP Masking, Structured JSON Logger, Metrics Sampler & Latency Stats (`KAN-211`)

**Files:**
- Create: `src/main/java/com/chat/server/logging/IpMasker.java`
- Create: `src/main/java/com/chat/server/logging/StructuredJsonLogger.java`
- Create: `src/main/java/com/chat/server/logging/ServerMetricsSampler.java`
- Create: `src/main/java/com/chat/loadtest/LatencyStats.java`
- Test: `src/test/java/com/chat/server/logging/IpMaskerTest.java`
- Test: `src/test/java/com/chat/server/logging/StructuredJsonLoggerTest.java`
- Test: `src/test/java/com/chat/loadtest/LatencyStatsTest.java`

**Interfaces:**
- Produces:
  - `IpMasker.maskIp(String rawIpOrEndpoint) -> String`
  - `IpMasker.maskSensitiveText(String text) -> String`
  - `StructuredJsonLogger(Path outputFile, String executorLabel) implements AutoCloseable` with `logEvent(String event, String connId, String rawIp, long processingMicros, String detail)` and `logMetricsSnapshot(double cpuPct, double heapMb, int platformThreads, int activeConnections)`
  - `ServerMetricsSampler(StructuredJsonLogger logger, Path metricsOutPath, String executorLabel, long intervalMs) implements AutoCloseable` with `onConnectionOpened()`, `onConnectionClosed()`, `getSummary()`, `close()`
  - `LatencyStats.fromNanos(long[] rttNanos) -> LatencyStats`

- [ ] **Step 1: Write failing tests (`IpMaskerTest`, `LatencyStatsTest`, `StructuredJsonLoggerTest`)** covering Review Focus edge cases (IPv4/IPv6/endpoint/null/embedded IP+email, empty/single/100-element latency arrays with finite checks, 40 virtual threads logging 1,000 JSONL lines concurrently).
- [ ] **Step 2: Run `mvn test` to confirm compilation fails before implementation**
- [ ] **Step 3: Implement `IpMasker`, `StructuredJsonLogger`, `ServerMetricsSampler`, and `LatencyStats`**
  - `StructuredJsonLogger`: shared `Gson` instance (`new GsonBuilder().disableHtmlEscaping().create()`), `LinkedBlockingQueue<String>(65536)` drained by a daemon writer thread using `BufferedWriter` UTF-8; `close()` sends sentinel/drains and flushes.
  - `ServerMetricsSampler`: scheduled `200ms` sampler using `com.sun.management.OperatingSystemMXBean.getProcessCpuLoad()`, `MemoryMXBean.getHeapMemoryUsage().getUsed()`, `ThreadMXBean.getThreadCount()`, normalizing negative/non-finite readings.
- [ ] **Step 4: Run `mvn test` to verify all unit tests pass** — Expected: `BUILD SUCCESS`, 0 failures.

---

### Task 3: TDD Minimal Server Upgrade (`FixedThreadPool(100)` vs `Virtual Threads`) (`KAN-212`)

**Files:**
- Create: `src/main/java/com/chat/server/config/ServerConfig.java`
- Modify: `src/main/java/com/chat/common/crypto/SSLUtil.java:89-101`
- Modify: `src/main/java/com/chat/server/ServerMain.java:17-105`
- Modify: `src/main/java/com/chat/server/core/ServerHandler.java:19-252`
- Modify: `src/main/java/com/chat/server/core/ServerManager.java:11-97`
- Test: `src/test/java/com/chat/loadtest/ServerConcurrencyIntegrationTest.java`

**Interfaces:**
- Consumes: `ServerConfig.fromArgs(String[] args)`, `StructuredJsonLogger`, `ServerMetricsSampler`, `IpMasker`.
- Produces: `ServerMain.startServer(ServerConfig config) -> ServerMain.RunningServer` (with `getPort()` and `close()`).

- [ ] **Step 1: Write failing integration test `ServerConcurrencyIntegrationTest`** verifying SSL/TLS login + `CHAT_MSG` roundtrip in both `FIXED` (20 clients) and `VIRTUAL` (150 clients) modes, plus clean shutdown and non-empty masked-IP `.jsonl` & `.json` metrics output.
- [ ] **Step 2: Run `mvn test -Dtest=ServerConcurrencyIntegrationTest` to verify failure**
- [ ] **Step 3: Implement `ServerConfig` and update `SSLUtil`, `ServerMain`, `ServerHandler`, `ServerManager`**
  - `SSLUtil`: add `createSSLServerSocket(int port, int backlog, SSLContext sslContext)` with `setReuseAddress(true)`.
  - `ServerMain`: support `ExecutorMode.FIXED` (`Executors.newFixedThreadPool(fixedThreads)`) and `ExecutorMode.VIRTUAL` (`Executors.newVirtualThreadPerTaskExecutor()`); remove `getSession()` from `accept()` thread; print `SERVER_READY port=<p> executor=<mode>` and flush stdout; support `--stop-on-stdin-eof` and `--load-test`.
  - `ServerHandler`: replace `synchronized` `send()` with `ReentrantLock` + `BufferedOutputStream`/`BufferedInputStream` + periodic `out.reset()` every 64 messages; perform `sslSocket.startHandshake()` on worker thread; lazily connect gRPC CensorBot only when `!loadTest`; skip `EmailService` when `loadTest || disableEmail`; log masked-IP events.
  - `ServerManager`: replace `synchronized` in `saveToHistory()` with `ReentrantLock`; skip `broadcastUserList()` in `loadTest` mode; use O(1) lookup via `RAMStorage.onlineUsers` in `sendPrivate()` and avoid duplicate echo when `target == sender`.
- [ ] **Step 4: Run `mvn test` to verify all unit + integration tests pass** — Expected: `BUILD SUCCESS`.

---

### Task 4: Build Load Test CLI (`LoadTestRunner` — `KAN-211`) & Benchmark Coordinator (`BenchmarkComparisonRunner` — `KAN-212`)

**Files:**
- Create: `src/main/java/com/chat/loadtest/LoadTestConfig.java`
- Create: `src/main/java/com/chat/loadtest/LoadTestResult.java`
- Create: `src/main/java/com/chat/loadtest/LoadTestRunner.java`
- Create: `src/main/java/com/chat/loadtest/BenchmarkComparisonRunner.java`
- Create: `run-loadtest.ps1`

**Interfaces:**
- Consumes: `ServerMain`, `SSLUtil.createClientSSLContext(truststorePath, password)`, `LatencyStats`, `IpMasker`.
- Produces:
  - `LoadTestRunner.runLoadTest(LoadTestConfig config) -> LoadTestResult`
  - `BenchmarkComparisonRunner.main(String[] args)` writing `docs/benchmarks/benchmark-summary.json`, `docs/benchmarks/sample-server-events-masked.jsonl`, and `logs/loadtest-*.json`.

- [ ] **Step 1: Implement `LoadTestConfig` and `LoadTestResult`** with sanitized finite double fields and masked target IP.
- [ ] **Step 2: Implement `LoadTestRunner`** using shared `SSLContext` + `Executors.newVirtualThreadPerTaskExecutor()`, gentle connection pacing (`0.15ms`/client), `LOGIN` -> `PROBE|<idx>` roundtrips -> synchronized session hold window (`holdMs`) -> `LOGOUT`, categorized error breakdown (`CONNECT_TIMEOUT`, `HANDSHAKE_TIMEOUT`, `LOGIN_TIMEOUT`, `READ_TIMEOUT`, `CONNECTION_RESET`, `EOF`, `OTHER`), and JSON export.
- [ ] **Step 3: Implement `BenchmarkComparisonRunner` and `run-loadtest.ps1`** orchestrating 8 isolated child `ServerMain` runs (`FIXED` vs `VIRTUAL` across `100`, `500`, `1000`, `2000` clients), extracting masked sample events to `docs/benchmarks/sample-server-events-masked.jsonl` and summary to `docs/benchmarks/benchmark-summary.json`.
- [ ] **Step 4: Run `mvn test-compile`** — Expected: `BUILD SUCCESS`.

---

### Task 5: Execute Full 100 / 500 / 1,000 / 2,000 Benchmark & Verify Zero Real-IP Leaks

**Files:**
- Output: `docs/benchmarks/benchmark-summary.json`
- Output: `docs/benchmarks/sample-server-events-masked.jsonl`
- Output: `logs/*` (gitignored)

- [ ] **Step 1: Run `mvn test-compile exec:java "-Dexec.mainClass=com.chat.loadtest.BenchmarkComparisonRunner"`**
- [ ] **Step 2: Verify Virtual Threads achieves low error rate (`<= 5%`) up to 2,000 clients and outperforms `FixedThreadPool(100)` at 500–2,000 clients.**
- [ ] **Step 3: Run `Select-String` regex audit on `docs/benchmarks/*` and `logs/*`** — Expected: 0 matches for `127.0.0.1`, `192.168.x.x`, or `10.x.x.x`.

---

### Task 6: Write Benchmark Report, Update `README.md` (PL.1.3), Verify Full Test Suite & Commit

**Files:**
- Create: `docs/LOAD_TEST_BENCHMARK_REPORT.md`
- Modify: `README.md`

- [ ] **Step 1: Write `docs/LOAD_TEST_BENCHMARK_REPORT.md`** with observed hardware/JDK specs, Before/After comparison table (`100` / `500` / `1,000` / `2,000`), bottleneck root-cause analysis (Context7 JEP 444/491), AI log analysis guide for `KAN-214`, AI usage log table (PL.2), and GitHub branch check for Duc & Nghia.
- [ ] **Step 2: Update `README.md`** to Appendix PL.1.3 standard (JDK 21+, Maven, ports/CLI flags, SSL setup, Server/Client/LoadTest commands, summary table).
- [ ] **Step 3: Check remote branches/PRs (`git ls-remote`)** for any new pushes from Duc/Nghia.
- [ ] **Step 4: Run `mvn clean test`** — Expected: `BUILD SUCCESS`, 100% pass.
- [ ] **Step 5: Commit all changes cleanly on `feat/kan-211-212-loadtest-vthreads`** (do not push without user request).

---

### Task 7: Update Jira (`KAN-211` -> `Done`, `KAN-212` -> `In Review`) via TWG

- [ ] **Step 1: Post markdown benchmark & verification comments on `KAN-211` and `KAN-212`.**
- [ ] **Step 2: Transition `KAN-211` to `Done` (`41`) and `KAN-212` to `In Review` (`31`).**
- [ ] **Step 3: Verify updated status via `twg jira workitem get`.**
