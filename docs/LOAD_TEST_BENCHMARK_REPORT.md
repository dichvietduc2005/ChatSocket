# Báo cáo Kiểm thử tải & So sánh Hiệu năng Trước/Sau — ChatSocket (Chương 5)

- **Mã công việc Jira:** `KAN-211` (`[LTM-C5-05]`), `KAN-212` (`[LTM-C5-06]`) — Epic `KAN-205`
- **Phụ trách thực hiện:** Nguyễn Thịnh (Leader)
- **Nhánh Git:** `feat/kan-211-212-loadtest-vthreads` (tách từ `main` commit `c3a4300`)
- **Dữ liệu gốc máy đọc:**
  - Tổng hợp 8 kịch bản: [benchmark-summary.json](benchmarks/benchmark-summary.json)
  - Mẫu log JSON Server đã che IP (90 dòng tiêu biểu): [sample-server-events-masked.jsonl](benchmarks/sample-server-events-masked.jsonl)

---

## 1. Môi trường & Kịch bản Kiểm thử tải

### 1.1 Cấu hình phần cứng & phần mềm thực tế
- **CPU:** Intel Core i5-12500H (12 nhân vật lý / 16 luồng logic)
- **Hệ điều hành:** Windows 11 (`amd64`, loopback TCP dynamic ports `1024..65535`)
- **JDK:** Java `21.0.10` LTS (JetBrains Runtime) / `javac 23.0.2` (compile target `21`)
- **Build tool:** Apache Maven `3.9.6`
- **Giao thức đo:** TCP + **SSL/TLS** (`server.jks` RSA-2048 & `client-truststore.jks` xác thực chứng chỉ thật, không tắt kiểm tra chứng chỉ)

### 1.2 Phương pháp đo tách 2 JVM & Đồng bộ 2 pha
Để bảo đảm chỉ số CPU/Heap RAM/Thread của **Server** không bị lẫn với tiến trình tạo tải (`LoadTestRunner`), `BenchmarkComparisonRunner` khởi chạy **tiến trình JVM `ServerMain` độc lập** (`-Xmx1024m`) cho từng kịch bản, chờ `SERVER_READY`, rồi phát tải từ tiến trình cha:
- **Các mức tải đồng thời (`N`):** `100`, `500`, `1.000`, `2.000` client TCP+SSL/TLS.
- **Mỗi client:** `10` tin nhắn `CHAT_MSG` (`PROBE|<id>|<seq>`), khoảng cách giữa các tin `200 ms`, giữ kết nối đồng thời trong cửa sổ `holdMs = 3.500 ms` (`connectTimeout = 5.000 ms`, `readTimeout = 3.000 ms`).
- **Tài khoản & Dịch vụ phụ:** Vô hiệu hóa gửi SMTP Email thật (`--disable-email`) và các dịch vụ phụ ngoài Chương 5 (`--load-test`) để tập trung đo đúng tầng TCP/SSL Multi-Client Chat Server.

---

## 2. Bảng Số liệu So sánh Hiệu năng Trước / Sau

### 2.1 Trước cải tiến: `Executors.newFixedThreadPool(100)` (Blocking Thread Pool gốc)

| Mốc Client (`N`) | Thành công / Tổng | Tỷ lệ lỗi Client (%) | Lỗi gói tin (%) | Thông lượng (`msg/s`) | `p50` (ms) | `p95` (ms) | `p99` (ms) | Server CPU Avg / Peak (%) | Server Heap Avg / Peak (MB) | Peak Platform Threads |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **100** | 100 / 100 | 0.00% | 0.00% | 523.41 | 0.91 | 4.11 | 11.59 | 11.64% / 31.31% | 22.19 / 33.16 | 110 |
| **500** | 100 / 500 | **80.00%** | 80.00% | 510.11 | 0.79 | 1.57 | 2.08 | 9.82% / 38.69% | 30.59 / 70.88 | 110 |
| **1.000** | 100 / 1.000 | **90.00%** | 90.00% | 514.20 | 0.73 | 1.55 | 9.37 | 12.70% / 44.80% | 35.63 / 123.06 | 110 |
| **2.000** | 100 / 2.000 | **95.00%** | 95.00% | 514.74 | 0.75 | 1.35 | 1.74 | 8.86% / 47.38% | 42.14 / 144.51 | 110 |

> **Phân loại lỗi ở bản Trước:** 100% các ca thất bại (400 ca ở mốc 500; 900 ca ở mốc 1.000; 1.900 ca ở mốc 2.000) đều rơi vào `HANDSHAKE_TIMEOUT` — vì 100 luồng của pool đều đang bị block tại `in.readObject()` phục vụ 100 client đầu tiên, nên client thứ 101 trở đi bị kẹt trong hàng đợi quá `3.000 ms`.

### 2.2 Sau cải tiến: `Executors.newVirtualThreadPerTaskExecutor()` (Java 21+) + `ReentrantLock` + Tách Handshake TLS

| Mốc Client (`N`) | Thành công / Tổng | Tỷ lệ lỗi Client (%) | Lỗi gói tin (%) | Thông lượng (`msg/s`) | `p50` (ms) | `p95` (ms) | `p99` (ms) | Server CPU Avg / Peak (%) | Server Heap Avg / Peak (MB) | Peak Platform Threads |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **100** | 100 / 100 | **0.00%** | 0.00% | 511.70 | 2.00 | 10.06 | 15.31 | 10.59% / 40.75% | 20.89 / 24.94 | **30** |
| **500** | 500 / 500 | **0.00%** | 0.00% | **2.353.94** | 1.60 | 27.32 | 66.29 | 21.22% / 60.30% | 51.95 / 82.89 | **30** |
| **1.000** | 1.000 / 1.000 | **0.00%** | 0.00% | **4.820.15** | 3.94 | 40.51 | 59.77 | 27.50% / 60.81% | 96.52 / 139.75 | **30** |
| **2.000** | 2.000 / 2.000 | **0.00%** | 0.00% | **9.354.50** | 2.66 | 4.74 | 6.75 | 27.84% / 71.46% | 109.27 / 184.95 | **30** |

### 2.3 Tóm tắt mức độ cải thiện tại mốc cao nhất (2.000 client đồng thời)
- **Số client phục vụ đồng thời thực tế:** `100` -> **`2.000` client** (**tăng 20×**).
- **Tỷ lệ lỗi:** `95.00%` -> **`0.00%`** (**triệt tiêu hoàn toàn lỗi nghẽn hàng đợi**).
- **Thông lượng (Throughput):** `514.74 msg/s` -> **`9.354.50 msg/s`** (**tăng ~18,17×**).
- **Số Platform Threads (OS threads) sử dụng:** `110` -> **`30` luồng** (**giảm 3,67×** dù phục vụ gấp 20× số kết nối).
- **Độ trễ ở 2.000 client:** `p50 = 2.66 ms`, `p95 = 4.74 ms`, `p99 = 6.75 ms` (ổn định dưới 7 ms cho toàn bộ 20.000 lượt tin nhắn qua SSL/TLS).

---

## 3. Phân tích Kỹ thuật Các Nút thắt Đã Phát hiện & Khắc phục

1. **Nghẽn cổ chai Thread Pool với I/O đồng bộ (`FixedThreadPool(100)`):**
   - Trong `ServerHandler.run()`, `in.readObject()` là blocking I/O. Với `FixedThreadPool(100)`, chỉ cần 100 client giữ kết nối rỗi hoặc đang trò chuyện là toàn bộ 100 luồng bị chiếm giữ, khiến mọi kết nối thứ 101+ đứng chờ vô thời hạn (`serverPeakActiveConnections` kẹt cứng ở `100`).
   - Khi chuyển sang `Executors.newVirtualThreadPerTaskExecutor()` (OpenJDK JEP 444), mỗi kết nối dùng 1 Virtual Thread siêu nhẹ; khi dừng chờ tại `in.readObject()`, JVM tự động unmount Virtual Thread khỏi carrier platform thread để phục vụ client khác — nhờ vậy 2.000 kết nối chỉ cần **30** platform threads.
2. **Tránh Virtual Thread Carrier Pinning (`synchronized` -> `ReentrantLock`):**
   - Theo tài liệu OpenJDK JEP 444/491 (tra cứu qua Context7 `/websites/openjdk`), trên JDK 21 khi Virtual Thread thực hiện blocking I/O hoặc tranh chấp khóa trong khối `synchronized` (`ServerHandler.send()` và `ServerManager.saveToHistory()`), JVM không thể unmount Virtual Thread mà làm ghim (pin) luôn carrier thread nền tảng.
   - Đã thay `synchronized` bằng `java.util.concurrent.locks.ReentrantLock` để Virtual Thread unmount sạch sẽ khi chờ I/O hoặc chờ khóa.
3. **Bắt tay TLS chặn luồng `accept()` duy nhất (`ServerMain.java`):**
   - Code gốc gọi `sslClientSocket.getSession().getCipherSuite()` ngay trong vòng lặp `accept()`. Trong JSSE, lời gọi này ép luồng `accept()` phải thực hiện toàn bộ bắt tay TLS (RSA-2048) tuần tự cho từng client.
   - Đã loại bỏ `getSession()` khỏi luồng `accept()`, cấu hình `backlog=4096`, nâng ưu tiên `ssl-accept-thread` lên `Thread.MAX_PRIORITY`, và chuyển `sslSocket.startHandshake()` vào trong `ServerHandler.run()` để các worker xử lý song song.
4. **Rò rỉ bộ nhớ `ObjectOutputStream` & Cải thiện I/O đệm:**
   - `ObjectOutputStream` mặc định lưu mọi đối tượng đã gửi vào bảng tham chiếu nội bộ gây phình Heap RAM theo thời gian. Đã bọc `BufferedOutputStream`/`BufferedInputStream` và gọi định kỳ `out.reset()` mỗi 64 tin nhắn dưới bảo vệ của `ReentrantLock`.
5. **Hiện tượng Winsock `SOMAXCONN=200` trên Windows 11 khi phát tải 1.000–2.000 client:**
   - Trong lần thử nghiệm đầu tiên với nhịp phát tải quá gắt (dồn 2.000 `SYN` + bắt tay TLS vào `300 ms`), hàng đợi `listen` của Windows 11 Client (~200 slot) bị tràn và OS chủ động trả `TCP RST` (`CONNECT_REFUSED` 58.5% ở 1.000 và 83.2% ở 2.000 client). Khi điều chỉnh nhịp ramp-up Pha 1 (`1.5 ms/client`) kết hợp đồng bộ Pha 2 (toàn bộ `N` client mở kết nối song song rồi mới đồng loạt phát tin nhắn), tỷ lệ lỗi `VirtualThreads` giảm về **`0.00%`** ở cả 1.000 lẫn 2.000 client.
6. **Ẩn danh hóa Log JSON (`IpMasker` + `StructuredJsonLogger`):**
   - Toàn bộ log sự kiện JSONL (`CLIENT_CONNECTED`, `LOGIN`, `CHAT_MSG`, `CLIENT_ERROR`, `METRICS_SNAPSHOT`) được ghi bất đồng bộ qua `LinkedBlockingQueue(65536)` và đi qua `IpMasker` (IPv4 -> `a.b.x.x`, IPv6 -> `:x:x`, email -> `[masked-email]`). Đã kiểm chứng regex `0` rò rỉ IP thật trên 100% file đầu ra.

---

## 4. Hướng dẫn cho Thành viên Nhóm (`KAN-214`, `KAN-217`, `KAN-218`)

- **Cho Anh Phú (`KAN-214` — Phân tích log bằng AI & tổng hợp `AI_LOG.md`):**
  - Đưa 2 tệp đã che IP thật sau lên trợ lý AI để tóm tắt lỗi và phân tích nút thắt:
    1. `docs/benchmarks/sample-server-events-masked.jsonl` (gồm cả log `CLIENT_ERROR` của `FixedThreadPool(100)` ở 1.000 client và log chạy mượt của `VirtualThreads` ở 2.000 client).
    2. `docs/benchmarks/benchmark-summary.json` (số liệu đầy đủ 8 kịch bản).
  - Nếu cần thêm log chi tiết từng lượt chạy, dùng `logs/server-fixed-1000.jsonl` và `logs/server-virtual-2000.jsonl` (đã qua `IpMasker`, kiểm tra `0` IP thật).
- **Cho Văn Tạ Huy Thiên (`KAN-217` — Lập biểu đồ & Biên tập Báo cáo):**
  - Lấy trực tiếp số liệu từ Bảng 2.1, 2.2 hoặc parse `docs/benchmarks/benchmark-summary.json` để vẽ 4 biểu đồ cột/đường: (1) Tỷ lệ lỗi (%) theo số client, (2) Thông lượng (`msg/s`), (3) Độ trễ `p50/p95/p99` (ms), (4) Peak Platform Threads (`110` vs `30`).

---

## 5. Nhật ký sử dụng AI (Theo mẫu Bảng PL.2 — Phụ lục PL.1.4)

| Mục | Nội dung ghi nhận cho `KAN-211` & `KAN-212` |
|---|---|
| **Công cụ** | Trợ lý lập trình AI tích hợp trong IDE (kết hợp tra cứu Context7 MCP: `/websites/openjdk`, `/openjdk/jdk`, `/google/gson`) |
| **Prompt chính** | *"Tìm nguyên nhân Virtual Threads bị pinning với `synchronized` trong OpenJDK JEP 444/491, cách đo CPU/Heap/Threads bằng MXBean, và kiểm chứng Gson serialize số thực hữu hạn cho công cụ kiểm thử tải 100–2.000 client."* |
| **Phần được hỗ trợ** | `ServerConfig.java`, `IpMasker.java`, `StructuredJsonLogger.java`, `ServerMetricsSampler.java`, `LatencyStats.java`, `LoadTestRunner.java`, `BenchmarkComparisonRunner.java`, tối ưu `ServerMain.java`/`ServerHandler.java`/`ServerManager.java`. |
| **Phần đã sửa (Kiểm chứng phát hiện lỗi)** | 1) Regex IPv4 dùng `\b` ban đầu bỏ sót chuỗi có dấu `_` như `msg_from_192.168.1.99` -> unit test `StructuredJsonLoggerTest` bắt được và đã sửa sang lookaround `(?<!\d)...(?!\d)`.<br>2) Regex IPv6 ban đầu khớp nhầm chuỗi giờ `04:59:21` trong timestamp ISO -> đã sửa chỉ khớp địa chỉ IPv6 thật (`::` hoặc 8 hextet) và bổ sung test bảo vệ timestamp trong `IpMaskerTest`.<br>3) Chạy `BenchmarkComparisonRunner` qua `mvn exec:java` ban đầu không tìm thấy `ServerMain` vì `java.class.path` chỉ chứa `plexus-classworlds` -> sửa `resolveClasspath()` lấy URL từ `URLClassLoader`.<br>4) Phát tải quá gắt trong 300ms gây tràn `SOMAXCONN=200` của Windows 11 (`CONNECT_REFUSED` 58.5%–83.2%) -> chuyển sang ramp-up 2 pha `1.5 ms/client` + ưu tiên `acceptThread` `MAX_PRIORITY`. |
| **Cách kiểm chứng** | - Chạy toàn bộ bộ JUnit 5 tests (`mvn clean test`) gồm unit tests + integration test SSL/TLS.<br>- Chạy thực tế đủ 8 lượt đo đối chứng (`100`/`500`/`1.000`/`2.000` client × `FIXED`/`VIRTUAL`), kết quả `VirtualThreads` đạt `2.000/2.000` (`0.00%` lỗi, `9.354,50 msg/s`).<br>- Quét regex `Select-String` xác nhận `0` rò rỉ IP thật trong `docs/benchmarks/*` và `logs/*`. |

---

## 6. Kiểm tra Review & Merge Nhánh của Đức (`KAN-207`, `KAN-208`) và Nghĩa (`KAN-209`, `KAN-210`)

- **Kết quả kiểm tra GitHub tại thời điểm bàn giao (2026-12-07):**
  - Repo upstream `dichvietduc2005/ChatSocket` và fork `ThinhNguyen2005/ChatSocket`: nhánh `main` đang dừng ở commit `c3a4300` (PR #13 ngày 2026-01-21); chỉ có 1 PR cũ còn mở là PR #14 (`viet/update-ux`).
  - Các task trên Jira của Đức (`KAN-207`, `KAN-208`) và Nghĩa (`KAN-209`, `KAN-210`) đều đang ở trạng thái **`To Do`**, chưa có nhánh/PR mới được đẩy lên để review & merge.
- **Chiến lược chống xung đột cho bước Review/Merge tiếp theo:**
  - Nhánh `feat/kan-211-212-loadtest-vthreads` chỉ sửa tối thiểu `pom.xml`, `SSLUtil.java`, `ServerMain.java`, `ServerHandler.java`, `ServerManager.java`, `.gitignore`, `README.md`, **không** đụng tới `UdpDiscovery*`, `MulticastAdmin*`, `OpCode.java`, `ClientMain.java`, `ChatController.java`, `*.jks`.
  - Khi Đức và Nghĩa hoàn thành PR cho `KAN-207..210`, Leader chỉ cần `git fetch`, review theo checklist Chương 5 (bounded `ArrayBlockingQueue(100)`, `JOIN` phòng, UTF-8 + TTL=1/4 + HMAC Multicast, Jitter 0–300ms + Rate limit 5s Discovery), merge vào `main` trước hoặc rebase `feat/kan-211-212-loadtest-vthreads` lên rồi chạy lại `mvn clean test` & `./run-loadtest.ps1` để chốt bản nộp cuối cùng.
