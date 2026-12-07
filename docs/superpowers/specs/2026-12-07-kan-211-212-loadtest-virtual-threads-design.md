# Thiết kế Kỹ thuật: Kiểm thử tải & Virtual Threads Java 21 cho ChatSocket (KAN-211 & KAN-212)

- **Ngày:** 2026-12-07
- **Tác giả / Leader:** Nguyễn Thịnh
- **Jira liên quan:** KAN-211 (`LTM-C5-05`), KAN-212 (`LTM-C5-06`), Epic KAN-205
- **Nhánh triển khai:** `feat/kan-211-212-loadtest-vthreads` (tách từ `main` commit `c3a4300`)
- **Tài liệu chuẩn tham chiếu:**
  - OpenJDK JEP 444 (Virtual Threads) & JEP 491 (Synchronize Virtual Threads without Pinning) qua Context7 (`/websites/openjdk`)
  - OpenJDK JDK Management & Socket API (`OperatingSystemMXBean`, `MemoryMXBean`, `ThreadMXBean`, `ServerSocket` backlog, `Socket.connect` / `setSoTimeout`) qua Context7 (`/openjdk/jdk`)
  - Google Gson (`Gson` thread-safety, `JsonWriter` finite numbers check) qua Context7 (`/google/gson`)
  - Giáo trình Lập trình mạng (TS. Đặng Nhân Cách, ThS. Bùi Dương Thế, 2026) — Chương 5 (Mục 5.2, 5.5, Case Study Chương 5, Lab 5.3) & Phụ lục PL.1.2–PL.1.4.

---

## 1. Mục đích & Lý do (Intent & Why)

Hệ thống `ChatSocket` hiện tại mới dừng lại ở demo chức năng cơ bản và sử dụng `Executors.newFixedThreadPool(100)` với I/O blocking truyền thống. Theo yêu cầu Case Study Chương 5 & Lab 5.3:
1. Hệ thống chat nội bộ cần phục vụ **500–2.000 client TCP đồng thời** qua SSL/TLS, đo đạc đầy đủ phân vị độ trễ (`p50`, `p95`, `p99`), thông lượng (`msg/s`), tỷ lệ lỗi (`%`), tài nguyên máy chủ (`CPU %`, `Heap RAM MB`, `Platform Threads`).
2. Máy chủ phải xuất **log JSON có cấu trúc đã che địa chỉ IP thật** để chuyển cho thành viên phân tích AI (`KAN-214`) và biên tập báo cáo (`KAN-217`).
3. Phải thực hiện đo đối chứng **Trước (`FixedThreadPool(100)`)** vs **Sau (`Executors.newVirtualThreadPerTaskExecutor()` trên Java 21+)** một cách công bằng, tái lập được bằng 1 lệnh, đồng thời giữ xung đột merge ở mức tối thiểu với các task của Đức (`KAN-207`, `KAN-208`) và Nghĩa (`KAN-209`, `KAN-210`).

---

## 2. Mục tiêu, Phi mục tiêu & Chống mục tiêu (Goals, Non-Goals, Anti-Goals)

### Goals
- Xây dựng bộ tạo tải đa kết nối đồng thời (`LoadTestRunner`) hỗ trợ `100`, `500`, `1.000`, `2.000` client TCP+SSL/TLS qua `client-truststore.jks` (không tắt kiểm tra chứng chỉ theo chuẩn PL.3.7).
- Ghi nhận và xuất JSON kết quả gồm: `p50`, `p95`, `p99`, `min`, `max`, `mean`, thông lượng (`msg/s`), tỷ lệ lỗi client & thông điệp, CPU/RAM/Thread của tiến trình Server.
- Ghi log sự kiện server dạng JSON Lines (`.jsonl`) bất đồng bộ (non-blocking bounded queue) và **che toàn bộ địa chỉ IP thật + thông tin nhạy cảm** qua `IpMasker`.
- Nâng cấp `pom.xml` lên Java 21 (`21.0.10` LTS đang cài đặt), cho phép chuyển đổi linh hoạt `--executor fixed|virtual` trên `ServerMain` để chạy đo đối chứng công bằng (`BenchmarkComparisonRunner`).
- Cập nhật `README.md` chuẩn cấu trúc bài nộp PL.1.3 và xuất báo cáo số liệu Trước/Sau tại `docs/LOAD_TEST_BENCHMARK_REPORT.md`.

### Non-Goals
- Không thay đổi logic giao diện JavaFX (`ClientMain`, `ChatController`), không thêm `OpCode` mới, không xóa `server.jks` / `client-truststore.jks` (thuộc phạm vi `KAN-207`, `KAN-208`).
- Không triển khai tính năng phòng chat `JOIN` hay `ArrayBlockingQueue(100)` trong `ServerHandler` của Đức (`KAN-208`) để tránh xung đột code.
- Không đẩy thay đổi lên remote khi chưa được Leader xác nhận.

### Anti-Goals
- **Không** chạy server và load-test client trong cùng một JVM rồi đo chung CPU/RAM (làm nhiễu số liệu Server).
- **Không** giữ `synchronized` quanh thao tác `ObjectOutputStream.writeObject()`/`flush()` khi chuyển sang Virtual Threads trên JDK 21 (sẽ gây carrier-thread pinning theo JEP 491).
- **Không** tắt SSL verification (`TrustAllCerts`) trong `LoadTestRunner`, và **không** gọi `EmailService` gửi SMTP thật khi load test.
- **Không** để lọt bất kỳ địa chỉ IP thật (`127.0.0.1`, `192.168.x.y`, `10.x.y.z`) hay mật khẩu SMTP nào vào JSON log, tài liệu hay báo cáo.

---

## 3. Ràng buộc hệ thống (Constraints)
- **JDK & Build:** Java 21+ (`javac 23.0.2` / Maven chạy JDK `21.0.10`), Maven `3.9.6`, JUnit Jupiter `5.10.2`, Gson `2.10.1`.
- **Hệ điều hành:** Windows 11 (`powershell.exe` 5.1); cần xử lý tắt tiến trình Server con sạch sẽ qua `--stop-on-stdin-eof` vì `Process.destroy()` trên Windows gọi `TerminateProcess` bỏ qua JVM shutdown hook.
- **Tham số hóa (PL.1.2):** Không gán cứng host/port/executor; đọc qua tham số dòng lệnh và biến môi trường (`CHAT_PORT`, `CHAT_EXECUTOR`, v.v.).
- **Gson safety (Context7 `/google/gson`):** `JsonWriter.value(Number)` ném `IllegalArgumentException` nếu gặp `Double.NaN` hoặc `Infinity`; mọi số liệu thống kê/MXBean phải chuẩn hóa hữu hạn (`Double.isFinite`) trước khi serialize.

---

## 4. Phân tích 6 lỗi kiến trúc của repo gốc (đối chiếu Context7 & Giáo trình)

1. **`pom.xml` khóa ở Java 17:** `<maven.compiler.source>17</maven.compiler.source>` không biên dịch được `Executors.newVirtualThreadPerTaskExecutor()` (API chuẩn Java 21 — JEP 444).
2. **`ServerMain.java` chặn bắt tay TLS trên luồng `accept()` duy nhất & backlog nhỏ:** Dòng `sslClientSocket.getSession().getCipherSuite()` nằm ngay trong vòng lặp `accept()`. Trong JSSE, `getSession()` kích hoạt `startHandshake()` đồng bộ, khiến toàn bộ 500–2.000 bắt tay TLS RSA-2048 bị xếp hàng tuần tự trên 1 luồng `accept()`, đồng thời `ServerSocket` dùng backlog mặc định (50) gây rớt kết nối SYN ở tải lớn. **Khắc phục:** Chỉ `accept()` trên luồng chính với `backlog=4096`, đẩy `startHandshake()` sang worker thread của `ExecutorService`.
3. **Pinning Virtual Thread do `synchronized` trong `ServerHandler.send()` và `ServerManager.saveToHistory()`:** Theo tài liệu OpenJDK JEP 444/491 (Context7 `/websites/openjdk`), trên JDK 21 khi một Virtual Thread thực hiện blocking socket I/O (`out.writeObject(msg); out.flush();`) hoặc tranh chấp monitor bên trong khối/hàm `synchronized`, JVM không thể unmount Virtual Thread khỏi carrier platform thread, dẫn đến cạn kiệt carrier pool. **Khắc phục:** Thay `synchronized` bằng `java.util.concurrent.locks.ReentrantLock` với `try { ... } finally { lock.unlock(); }`.
4. **Rò rỉ Heap RAM do `ObjectOutputStream` giữ tham chiếu:** `ObjectOutputStream` cache mọi object đã ghi trong bảng handle suốt vòng đời kết nối; khi gửi hàng chục nghìn `ChatMessage` sẽ tăng Heap nhanh chóng. **Khắc phục:** Định kỳ gọi `out.reset()` mỗi 64 tin nhắn ghi thành công và bọc `BufferedOutputStream`/`BufferedInputStream` để giảm syscall.
5. **Nút thắt phụ trợ khi chịu tải:**
   - `ServerManager.broadcastUserList()` có độ phức tạp $O(N^2)$ cho $N$ user khi mỗi client login/logout liên tiếp.
   - `MulticastAdminServer` tạo thread chạy `Scanner(System.in).nextLine()` — khi chạy nền không có stdin hoặc khi `System.in` đóng có thể gây lỗi/tốn CPU.
   - `CensorBotServer` nạp `banned_words.txt` (80KB) và quét tuyến tính qua gRPC đồng bộ cho từng tin nhắn.
   - `EmailService` kích hoạt `CompletableFuture` gửi Gmail SMTP thật khi người nhận offline.
   - **Khắc phục:** Bổ sung chế độ `--load-test` (chỉ mở lõi TCP/SSL Chat Server, tắt dịch vụ phụ và bão `broadcastUserList()`, giữ `sendPrivate` $O(1)$ qua `RAMStorage.onlineUsers`) và cờ `--disable-email`.
6. **Thiếu Logging JSON có cấu trúc & Che IP:** Repo gốc chỉ `System.out.println` dạng văn bản thô không đồng bộ định dạng, không tính phân vị độ trễ và có nguy cơ lộ IP thật. **Khắc phục:** Bổ sung `IpMasker`, `StructuredJsonLogger` (JSONL queue bất đồng bộ), `ServerMetricsSampler` (CPU/Heap/Threads MXBeans).

---

## 5. Các phương án cân nhắc (Approaches)

- **Phương án A (Đo trong 1 JVM duy nhất):** Chạy Server và 2.000 client trên cùng 1 tiến trình JVM.
  - *Nhược điểm:* `OperatingSystemMXBean.getProcessCpuLoad()` và `MemoryMXBean` đo gộp cả client lẫn server, làm sai lệch hoàn toàn mức tiêu thụ tài nguyên của Server. **Loại.**
- **Phương án B (Sửa lại toàn bộ Server dùng NIO Selector / Netty hoặc Plain Text Framing):**
  - *Nhược điểm:* Đập bỏ toàn bộ giao thức `ObjectOutputStream`/`ChatMessage` hiện có của nhóm, xung đột trực tiếp với code của Đức & Nghĩa, và đi lệch yêu cầu `KAN-212` (so sánh `FixedThreadPool(100)` vs `Executors.newVirtualThreadPerTaskExecutor()` trên nền code hiện tại). **Loại.**
- **Phương án C (Được chọn — 2 tiến trình JVM tách biệt + Tối thiểu hóa vùng sửa Server):**
  - `BenchmarkComparisonRunner` khởi chạy tiến trình JVM `ServerMain` độc lập cho từng cấu hình (`--executor fixed` vs `--executor virtual`), chờ `SERVER_READY`, sau đó phát tải từ tiến trình JVM LoadTest qua SSL/TLS thật, thu thập MXBean metrics riêng của Server và kết hợp với thống kê RTT phía LoadTest.
  - Sửa tối thiểu `ServerMain`, `ServerHandler`, `ServerManager`, `SSLUtil`, giữ nguyên API công khai cũ để không xung đột nhánh Đức & Nghĩa.

---

## 6. Kiến trúc & Đặc tả dữ liệu

### 6.1 Luồng phối hợp đo tải 2 JVM & Cơ chế Ramp-up 2 pha
```text
[BenchmarkComparisonRunner JVM]
   |-- spawn ProcessBuilder: java -Xmx1024m ServerMain --executor fixed|virtual --load-test --stop-on-stdin-eof
   |<-- stdout: "SERVER_READY port=<p> executor=<mode>"
   |-- LoadTestRunner (N=100|500|1000|2000 Virtual Threads, shared SSLContext)
   |       |-- Pha 1 (Ramp-up 1.5ms/client): Connect + TLS Handshake + LOGIN -> đồng bộ tại chatStartNano
   |       |<==== Pha 2 (Concurrent Chat & Hold 3.5s): N*10 CHAT_MSG qua SSL/TLS ====> [ServerMain JVM]
   |       |                                                                       |-- accept(MAX_PRIORITY) -> pool.execute
   |       |                                                                       |-- ReentrantLock send() + Buffered streams
   |       |                                                                       |-- StructuredJsonLogger (.jsonl, IP masked)
   |       |                                                                       |-- ServerMetricsSampler (200ms MXBeans)
   |-- close child stdin (EOF) --> ServerMain graceful shutdown & writes server-metrics.json
   |-- merge LoadTestResult + ServerMetricsSummary -> logs/loadtest-*.json & docs/benchmarks/benchmark-summary.json
```
*Ghi chú thực nghiệm trên Windows 11 Client/Workstation:* Winsock giới hạn hàng đợi `listen` (`SOMAXCONN`) thực tế ở ~200 kết nối chưa `accept()` trên loopback và trả `TCP RST` (`CONNECT_REFUSED`) nếu dồn 1.000–2.000 `SYN` + bắt tay TLS RSA-2048 trong 300ms trên cùng máy 16 luồng CPU. Việc dàn nhịp ramp-up `1.5 ms/client` kết hợp `acceptThread.setPriority(Thread.MAX_PRIORITY)` và đồng bộ **Pha 2** giúp toàn bộ `100` / `500` / `1.000` / `2.000` kết nối SSL/TLS mở đồng thời 100% trong cửa sổ `holdMs = 3.500ms` mà không bị OS từ chối giả ở tầng TCP.

### 6.2 Quy tắc che IP & dữ liệu nhạy cảm (`IpMasker`)
- **IPv4:** `a.b.c.d` (kể cả dạng `/127.0.0.1:54321`) -> `a.b.x.x` (ví dụ `127.0.0.1` -> `127.0.x.x`, `192.168.1.45` -> `192.168.x.x`).
- **IPv6:** giữ tối đa 2 nhóm hex đầu + `:x:x::x` (ví dụ `::1` -> `::x`, `fe80:0:0:0:202:b3ff:fe1e:8329` -> `fe80:0:x:x`).
- **Thông điệp tự do (`maskSensitiveText`):** Quét regex IPv4, IPv6 và email (`user@domain`) để thay thế trước khi ghi bất kỳ trường `error` hay `message` nào vào JSON log.

### 6.3 Lược đồ JSON Log (`StructuredJsonLogger` — mỗi dòng 1 JSON object)
```json
{
  "timestamp": "2026-12-07T04:45:12.345Z",
  "event": "CHAT_MSG_OK",
  "connId": "conn-0042",
  "maskedIp": "127.0.x.x",
  "executor": "VIRTUAL",
  "processingMicros": 312,
  "detail": "msg_roundtrip"
}
```
Sự kiện `METRICS_SNAPSHOT` định kỳ ghi thêm `cpuPct`, `heapMb`, `platformThreads`, `activeConnections`.

### 6.4 Lược đồ Báo cáo Benchmark Tổng hợp (`docs/benchmarks/benchmark-summary.json`)
Chứa metadata môi trường (OS, CPU cores, Java version, JDK vendor, TLS protocol) và mảng `runs` cho 8 kịch bản (`FIXED` / `VIRTUAL` × `100` / `500` / `1000` / `2000`), mỗi phần tử gồm: `executorLabel`, `targetClients`, `messagesPerClient`, `connectedClients`, `completedClients`, `failedClients`, `clientErrorRatePct`, `totalMessagesSent`, `totalMessagesAcked`, `failedMessages`, `overallOperationErrorRatePct`, `durationMs`, `throughputMsgPerSec`, `p50Ms`, `p95Ms`, `p99Ms`, `meanMs`, `minMs`, `maxMs`, `serverCpuAvgPct`, `serverCpuPeakPct`, `serverHeapAvgMb`, `serverHeapPeakMb`, `serverPlatformThreadsPeak`, `serverPeakActiveConnections`, `errorBreakdown`.

---

## 7. Kế hoạch kiểm chứng (Verification Plan)
1. **Unit & Concurrency Tests (JUnit 5):**
   - `IpMaskerTest`: che IPv4, IPv6, endpoint `/ip:port`, chuỗi lỗi chứa IP/email, đầu vào null/rỗng.
   - `LatencyStatsTest`: mảng rỗng không sinh `NaN`/`Infinity`, 1 phần tử, 100 phần tử `p50 <= p95 <= p99 <= max`.
   - `StructuredJsonLoggerTest`: 40 Virtual Threads ghi đồng thời 1.000 dòng JSONL hợp lệ, không chứa IP thật.
   - `ServerConcurrencyIntegrationTest`: chạy thật SSL/TLS ở cả `FIXED` và `VIRTUAL`, xác nhận trao đổi tin nhắn, log JSONL và metrics JSON.
2. **Benchmark Thực tế:** Chạy `BenchmarkComparisonRunner` với đủ 8 lượt (`100`, `500`, `1.000`, `2.000` client × `FIXED`/`VIRTUAL`).
3. **Quét chống rò rỉ IP thật:** Dùng `Select-String` kiểm tra 100% file trong `docs/benchmarks/` và `logs/` không còn xuất hiện `127.0.0.1`, `192.168.x.y`, `10.x.y.z`.
4. **Build sạch:** `mvn clean test` đạt `BUILD SUCCESS`.
