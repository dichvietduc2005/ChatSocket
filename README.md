# ChatSocket — Ứng dụng Chat Đa Dịch Vụ (Chương 5 Lập Trình Mạng)

Dự án ứng dụng Chat Multi-Client trên nền **Java Socket (TCP + SSL/TLS, UDP Broadcast/Unicast/Multicast)** kết hợp **Java 21 Virtual Threads**, công cụ kiểm thử tải `100 / 500 / 1.000 / 2.000` client đồng thời, ghi log JSON có cấu trúc đã che IP thật, và bộ benchmark đối chứng Trước/Sau.

---

## 1. Môi trường & Phiên bản chuẩn (Theo Phụ lục PL.1.1 – PL.1.3)

| Thành phần | Phiên bản yêu cầu / kiểm chứng |
|---|---|
| **Ngôn ngữ** | Java (`JDK 21 LTS` trở lên — đã kiểm chứng trên JDK `21.0.10` / `23.0.2`) |
| **Build & Dependency** | Apache Maven `3.9.6+` (`pom.xml` target Java `21`) |
| **Giao diện (GUI)** | JavaFX `17.0.6` |
| **JSON & Logging** | Google Gson `2.10.1` + `StructuredJsonLogger` (JSONL che IP) |
| **Kiểm thử tự động** | JUnit Jupiter `5.10.2` (`maven-surefire-plugin` `3.2.5`) |
| **Dịch vụ phụ trợ** | gRPC `1.54.0`, Protobuf `3.25.3`, Java-WebSocket `1.5.3`, JavaMail `1.6.2` |

---

## 2. Cấu trúc Dự án (Chuẩn PL.1.3)

```text
ChatSocket/
├── README.md                                  # Tài liệu hướng dẫn cài đặt, chạy & kết quả
├── pom.xml                                    # Cấu hình Maven (Java 21, JavaFX, gRPC, Gson, JUnit 5)
├── run-loadtest.ps1                           # Script PowerShell chạy benchmark & kiểm thử tải
├── create-keystore.ps1 / .bat / .sh           # Script tạo chứng chỉ SSL/TLS nội bộ
├── src/
│   ├── main/java/com/chat/
│   │   ├── client/                            # JavaFX GUI Client, TCP/SSL Client, UDP Buzz, Discovery
│   │   ├── common/                            # ChatMessage, User, OpCode, NetworkConstants, SSLUtil
│   │   ├── bot/                               # gRPC CensorBotServer
│   │   ├── server/
│   │   │   ├── ServerMain.java                # TCP/SSL Multi-Client Server (FixedPool / VirtualThreads)
│   │   │   ├── config/ServerConfig.java       # Đọc tham số CLI & biến môi trường (PL.1.2)
│   │   │   ├── core/                          # ServerHandler (ArrayBlockingQueue 100 + Virtual Writer), ServerManager (Rooms)
│   │   │   ├── logging/                       # IpMasker, StructuredJsonLogger, ServerMetricsSampler
│   │   │   ├── memory/                        # RAMStorage
│   │   │   ├── network/                       # HttpFileServer, UdpDiscoveryServer, MulticastAdminServer, WebSocketServer
│   │   │   └── service/                       # EmailService
│   │   └── loadtest/                          # LoadTestRunner, BenchmarkComparisonRunner, LatencyStats
│   └── test/java/com/chat/                    # JUnit 5 Unit & Integration tests (IpMasker, LatencyStats, Logger, SSL Concurrency)
└── docs/
    ├── LOAD_TEST_BENCHMARK_REPORT.md          # Báo cáo số liệu Trước/Sau & Nhật ký AI (PL.1.4)
    └── benchmarks/
        ├── benchmark-summary.json             # Kết quả JSON 8 kịch bản (100/500/1000/2000 x Fixed/Virtual)
        └── sample-server-events-masked.jsonl  # Log JSONL mẫu đã che IP thật phục vụ phân tích AI
```

---

## 3. Cài đặt & Khởi tạo Chứng chỉ SSL/TLS

### 3.1 Biên dịch & Chạy kiểm thử đơn vị / tích hợp
```powershell
mvn clean test
```

### 3.2 Tạo Keystore / Truststore SSL (nếu chưa có `server.jks`, `client-truststore.jks`)
```powershell
# Windows PowerShell
.\create-keystore.ps1

# Linux / macOS
chmod +x create-keystore.sh
./create-keystore.sh
```

---

## 4. Hướng dẫn Chạy Server, Client & Kiểm thử tải

Mọi tham số địa chỉ IP, cổng và mô hình xử lý luồng đều được truyền qua **tham số dòng lệnh** hoặc **biến môi trường** (`CHAT_HOST`, `CHAT_PORT`, `CHAT_EXECUTOR`, v.v.) theo quy ước Phụ lục PL.1.2.

### 4.1 Chạy Server theo cấu hình Chương 5 (gọn) hoặc Đầy đủ đa dịch vụ
```powershell
# Mặc định (gọn Chương 5: TCP/SSL + UDP Discovery + UDP Multicast; tắt Bot/HTTP/WebSocket)
mvn exec:java "-Dexec.mainClass=com.chat.server.ServerMain" "-Dexec.args=--host 0.0.0.0 --port 8889 --executor virtual --chapter5-only"

# Bật toàn bộ dịch vụ phụ trợ (gRPC CensorBot, HTTP File, WebSocket, Discovery, Multicast)
mvn exec:java "-Dexec.mainClass=com.chat.server.ServerMain" "-Dexec.args=--host 0.0.0.0 --port 8889 --executor virtual --all-services"

# Tùy chọn TCP thuần (Lab 5.1) & giới hạn hàng đợi gửi cho từng client (mặc định 100)
mvn exec:java "-Dexec.mainClass=com.chat.server.ServerMain" "-Dexec.args=--host 127.0.0.1 --port 8888 --plain-tcp --send-queue-capacity 100"
```

Các cờ bật/tắt dịch vụ linh hoạt khác: `--enable-udp-discovery` / `--disable-udp-discovery`, `--enable-multicast` / `--disable-multicast`, `--enable-censor-bot`, `--enable-http-file`, `--enable-websocket` (tương ứng các biến môi trường `CHAT_ENABLE_*`, `CHAT_PLAIN_TCP`, `CHAT_SEND_QUEUE_CAPACITY`).

**Lệnh quản lý phòng chat (Lab 5.1):**
- Tạo hoặc tham gia phòng: `JOIN <tên_phòng>` hoặc `/join <tên_phòng>` (tối đa 64 ký tự, không chứa khoảng trắng; mặc định phòng `general`).
- Rời phòng hiện tại để quay về `general`: `/leave` (hoặc gửi gói `OpCode.LEAVE_ROOM`).
- Khi client đọc quá chậm làm đầy `ArrayBlockingQueue(100)`, server chủ động ngắt kết nối client chậm mà không làm nghẽn các client khác và phát thông báo `LEFT` cho phòng.

### 4.2 Chạy Server chế độ Load-Test & Ghi log JSON đã che IP
```powershell
# Chế độ Sau cải tiến (Java 21 Virtual Threads)
mvn exec:java "-Dexec.mainClass=com.chat.server.ServerMain" "-Dexec.args=--host 0.0.0.0 --port 8889 --executor virtual --load-test --disable-email --log-json logs/server-virtual.jsonl --metrics-out logs/server-metrics-virtual.json"

# Chế độ Trước cải tiến (FixedThreadPool 100)
mvn exec:java "-Dexec.mainClass=com.chat.server.ServerMain" "-Dexec.args=--host 0.0.0.0 --port 8889 --executor fixed --threads 100 --load-test --disable-email --log-json logs/server-fixed.jsonl --metrics-out logs/server-metrics-fixed.json"
```

### 4.3 Chạy Client JavaFX GUI

Đặt bản tin cậy của `client-truststore.jks` cạnh `pom.xml` hoặc cấu hình `CHAT_TRUSTSTORE`. Dùng truststore tương ứng với chứng chỉ đang phục vụ ở server.

```powershell
mvn javafx:run
```

### 4.4 Chạy Công cụ Kiểm thử tải (`LoadTestRunner`) & Benchmark Trước/Sau (`BenchmarkComparisonRunner`)
```powershell
# Chạy toàn bộ ma trận so sánh Trước/Sau (100 / 500 / 1.000 / 2.000 client x FixedThreadPool(100) vs VirtualThreads)
.\run-loadtest.ps1 -Mode benchmark

# Hoặc chạy trực tiếp bằng Maven:
mvn test-compile exec:java "-Dexec.mainClass=com.chat.loadtest.BenchmarkComparisonRunner"

# Chạy lẻ công cụ tạo tải với số lượng client tùy chọn (khi Server đang chạy ở cổng 8889):
.\run-loadtest.ps1 -Mode single -Executor virtual -Clients 1000 -TargetHost 127.0.0.1 -Port 8889
```

---

## 5. Cổng mạng Hệ thống

| Giao thức | Cổng | Mục đích |
|---|---:|---|
| **TCP + SSL/TLS** | `8889` | Kênh Chat chính (1-1, nhóm, đăng nhập, mã hóa TLS) |
| **UDP Multicast/Broadcast** | `16001` | Khám phá server LAN (`239.1.2.4`) |
| **UDP Unicast** | `9998` | Tính năng Buzz (rung cửa sổ + âm thanh) |
| **UDP Multicast** | `9997` | Thông báo khẩn cấp từ Admin (`230.0.0.1`) |
| **HTTP / WebSocket** | `8080` / `8887` | Truyền tệp tĩnh/upload ảnh & stream log realtime |
| **gRPC** | `50051` | CensorBot lọc từ ngữ vi phạm |

Xem yêu cầu nâng cấp đồng thời, cấu hình discovery, khóa Ed25519, truststore và TTL trong [hướng dẫn triển khai](IMPLEMENTATION_GUIDE.md#2-khám-phá-dịch-vụ-lan-kan-210).

---

## 6. Kết quả Benchmark Trước / Sau (SSL/TLS — 100 đến 2.000 Client)

Kết quả thực nghiệm trên Windows 11 / Intel Core i5-12500H (12C/16T) / JDK 21.0.10 LTS (chi tiết xem [docs/LOAD_TEST_BENCHMARK_REPORT.md](docs/LOAD_TEST_BENCHMARK_REPORT.md)):

| Cấu hình Server | Clients | Thành công | Tỷ lệ lỗi (%) | Thông lượng (`msg/s`) | `p50` (ms) | `p95` (ms) | `p99` (ms) | Peak Platform Threads |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `FixedThreadPool(100)` | 100 | 100 / 100 | 0.00% | 523.41 | 0.91 | 4.11 | 11.59 | 110 |
| `FixedThreadPool(100)` | 500 | 100 / 500 | 80.00% | 510.11 | 0.79 | 1.57 | 2.08 | 110 |
| `FixedThreadPool(100)` | 1,000 | 100 / 1,000 | 90.00% | 514.20 | 0.73 | 1.55 | 9.37 | 110 |
| `FixedThreadPool(100)` | 2,000 | 100 / 2,000 | 95.00% | 514.74 | 0.75 | 1.35 | 1.74 | 110 |
| **`VirtualThreads(Java21)`** | **100** | **100 / 100** | **0.00%** | **511.70** | 2.00 | 10.06 | 15.31 | **30** |
| **`VirtualThreads(Java21)`** | **500** | **500 / 500** | **0.00%** | **2,353.94** | 1.60 | 27.32 | 66.29 | **30** |
| **`VirtualThreads(Java21)`** | **1,000** | **1,000 / 1,000** | **0.00%** | **4,820.15** | 3.94 | 40.51 | 59.77 | **30** |
| **`VirtualThreads(Java21)`** | **2,000** | **2,000 / 2,000** | **0.00%** | **9,354.50** | 2.66 | 4.74 | 6.75 | **30** |

---

## 7. Tài liệu liên quan
- Báo cáo hiệu năng & phân tích nút thắt: [docs/LOAD_TEST_BENCHMARK_REPORT.md](docs/LOAD_TEST_BENCHMARK_REPORT.md)
- Hướng dẫn triển khai & tóm tắt tính năng hệ thống: [IMPLEMENTATION_GUIDE.md](IMPLEMENTATION_GUIDE.md), [PROJECT_SUMMARY.md](PROJECT_SUMMARY.md)
