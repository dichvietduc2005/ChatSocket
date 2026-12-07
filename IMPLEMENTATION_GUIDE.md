# ChatSocket Implementation Guide

Hướng dẫn sử dụng các tính năng đã triển khai: UDP Buzz, khám phá dịch vụ LAN, thông báo khẩn cấp qua Multicast và SSL/TLS

## 1. UDP Buzz - Rung cửa sổ & Âm thanh

### Tính năng
- Gửi gói tin UDP Unicast để rung cửa sổ
- Phát âm thanh (beep 800Hz) khi nhận BUZZ
- Cửa sổ rung lên 10 lần với amplitude 5px

### Cách sử dụng

#### Khởi động Buzz Listener (Client startup)
```java
TcpClient tcpClient = new TcpClient();
Stage primaryStage = new Stage();
tcpClient.initBuzzListener(primaryStage);  // Lắng nghe BUZZ từ port 9998
```

#### Gửi BUZZ đến client khác
```java
String targetIP = "192.168.1.100";  // IP của client đích
tcpClient.sendBuzz(targetIP);
```

#### Dừng listener (Application shutdown)
```java
tcpClient.stopBuzzListener();
```

### Port
- **UDP Port 9998** (NetworkConstants.UDP_BUZZ_PORT)

---

## 2. Khám phá dịch vụ LAN (KAN-210)

Khi mở màn hình kết nối, client gửi một gói `DISCOVER chat` tới nhóm `239.1.2.4:16001` (TTL 1). Server chờ ngẫu nhiên 0–300 ms rồi phản hồi unicast `SERVICE chat <port>` về địa chỉ và cổng nguồn của client. `<port>` là cổng TLS mà server đã bind, kể cả khi cấu hình cổng động.

Client lấy IP từ gói phản hồi, bỏ qua phản hồi sai định dạng và gộp các địa chỉ trùng IP/cổng. Danh sách server tìm được xuất hiện trên màn hình kết nối. Chọn một server để điền IP và cổng tự động. Nút **Tìm lại** gửi tối đa một yêu cầu mỗi 5 giây.

- Đặt `CHAT_DISCOVERY_MODE=broadcast` trên client để gửi broadcast thay cho multicast. Server nhận cả hai loại yêu cầu trên UDP `16001`.
- Có thể đặt `CHAT_LAN_IP` là địa chỉ IPv4 cục bộ của card mạng cần dùng trên từng máy, ví dụ khi có thêm card VPN. Giá trị này cũng áp dụng cho thông báo khẩn cấp.

---

## 3. Thông báo khẩn cấp qua Multicast (KAN-209)

Server phát UDP multicast đến `230.0.0.1:9997`. Mỗi gói có mã nhận dạng UUID (`msgId`), timestamp theo mili giây, văn bản UTF-8 và chữ ký HMAC-SHA-256. Client xác thực chữ ký, loại gói quá 30 giây, timestamp đi trước quá 5 giây và thông báo đã hiển thị, đồng thời giới hạn hiển thị một thông báo mỗi giây.

Trước khi khởi động, thiết lập cùng khóa Base64 trong `CHAT_ADMIN_MULTICAST_KEY` ở cả server và client. Tạo khóa ngẫu nhiên 32 byte trên server rồi cung cấp cùng giá trị cho các client tin cậy. Ai có khóa chung đều có thể ký thông báo.

```powershell
$keyBytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($keyBytes)
$rng.Dispose()
$env:CHAT_ADMIN_MULTICAST_KEY = [Convert]::ToBase64String($keyBytes)
```

TTL mặc định là `1`. Đặt `CHAT_ADMIN_MULTICAST_TTL=4` ở server trước khi chạy để dùng TTL 4. Với server chạy chế độ đầy đủ, gõ nội dung có dấu trong console và nhấn Enter. Trên Windows, chạy `chcp 65001` trong terminal server trước khi khởi động để nhập tiếng Việt qua UTF-8. Thông báo hợp lệ xuất hiện ở đầu cửa sổ chat và được lưu trong kênh **ADMIN CHAT**. Để kiểm tra TTL trên Wireshark, dùng bộ lọc `ip.dst == 230.0.0.1 && udp.dstport == 9997` và xem trường `ip.ttl`.
\\
---

## 4. SSL/TLS - Mã hóa truyền thông

### Tính năng
- Tất cả TCP traffic được mã hóa TLS
- Tạo keystore tự ký (self-signed)
- Hỗ trợ cả server (keystore) và client (truststore)

### Setup - Tạo Keystore

#### Windows
```bash
create-keystore.bat
```

#### Linux/macOS
```bash
chmod +x create-keystore.sh
./create-keystore.sh
```

**Kết quả:**
- `server.jks` - Server keystore (chứa private key)
- `client-truststore.jks` - Client truststore (chứa public cert)
- `server.cer` - Certificate (có thể xóa)
- Password: `changeme`

### Cách sử dụng

#### Server - Khởi động SSL ServerSocket
```java
import com.chat.common.crypto.SSLUtil;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLContext;

SSLContext sslContext = SSLUtil.createServerSSLContext("server.jks", "changeme");
SSLServerSocket sslServerSocket = SSLUtil.createSSLServerSocket(
    NetworkConstants.TCP_SSL_PORT,  // Port 8889
    sslContext
);

while (true) {
    SSLSocket sslSocket = (SSLSocket) sslServerSocket.accept();
    System.out.println("Client connected via: " + sslSocket.getSession().getCipherSuite());
    
    // Handle như socket thường
    new Thread(new ServerHandler(sslSocket)).start();
}
```

#### Client - Kết nối SSL
```java
import com.chat.common.crypto.SSLUtil;
import javax.net.ssl.SSLSocket;

// Option 1: Trust all (demo only)
SSLContext sslContext = SSLUtil.createClientSSLContext();

// Option 2: Use truststore (recommended)
// SSLContext sslContext = SSLUtil.createClientSSLContext("client-truststore.jks", "changeme");

SSLSocket sslSocket = SSLUtil.createSSLSocket(
    "192.168.1.100",  // Server IP
    NetworkConstants.TCP_SSL_PORT,  // Port 8889
    sslContext
);

System.out.println("Connected securely with: " + sslSocket.getSession().getCipherSuite());

// Sử dụng SSL socket
ObjectOutputStream oos = new ObjectOutputStream(sslSocket.getOutputStream());
ObjectInputStream ois = new ObjectInputStream(sslSocket.getInputStream());
```

### Port
- **SSL/TLS Port**: 8889 (NetworkConstants.TCP_SSL_PORT)
- **Normal TCP Port**: 8888

### Xác minh Encryption

Dùng Wireshark để kiểm tra:
1. Port 8888 → plaintext messages (readable)
2. Port 8889 → encrypted TLS handshake + ciphertext (not readable)

```bash
# Filter trong Wireshark
tcp.port == 8889
```

---

## Integration Checklist

### Client Startup
```java
public class ClientMain extends Application {
    private TcpClient tcpClient;
    
    @Override
    public void start(Stage primaryStage) throws Exception {
        tcpClient = new TcpClient();
        
        // 1. Khởi động UDP Buzz listener
        tcpClient.initBuzzListener(primaryStage);
        
        // 2. Khởi động Multicast listener (nếu có TextArea)
        TextArea notificationArea = new TextArea();
        tcpClient.startMulticastListener(notificationArea);
        
        // 3. Tự động tìm server
        UdpDiscovery.discoverServer()
            .thenAccept(serverAddress -> {
                if (serverAddress != null) {
                    System.out.println("Connecting to: " + serverAddress);
                    connectToServer(serverAddress);  // Kết nối TCP/SSL
                }
            });
        
        primaryStage.setOnCloseRequest(e -> shutdown());
        primaryStage.show();
    }
    
    private void shutdown() {
        tcpClient.stopBuzzListener();
        tcpClient.stopMulticastListener();
    }
}
```

### Server Startup

Chạy `com.chat.server.ServerMain` ở chế độ đầy đủ. Sau khi bind TLS, server tự khởi động discovery với cổng TLS thực tế và bộ gửi multicast nếu đã thiết lập khóa HMAC.

---

## Network Configuration Summary

| Feature | Protocol | Port | Address |
|---------|----------|------|---------|
| TCP Chat (Normal) | TCP | 8888 | Server IP |
| TCP Chat (Secured) | SSL/TLS | 8889 | Server IP |
| UDP Discovery | UDP Multicast/Broadcast | 16001 | 239.1.2.4 hoặc địa chỉ broadcast của LAN |
| UDP Buzz | UDP Unicast | 9998 | Target Client IP |
| Multicast Admin | UDP Multicast | 9997 | 230.0.0.1 |

---

## Troubleshooting

### 1. Discovery không tìm thấy server
- Kiểm tra firewall cho UDP port 16001
- Kiểm tra server đang chạy `UdpDiscoveryServer`
- Kiểm tra card mạng dùng để tìm server. Nếu mạng chặn multicast, thử chế độ broadcast.

### 2. Buzz không được nghe
- Kiểm tra firewall cho UDP port 9998
- Kiểm tra `initBuzzListener()` được gọi
- Sử dụng IP address chính xác của target client

### 3. Multicast không nhận thông báo
- Kiểm tra khóa HMAC giống nhau, đồng hồ được đồng bộ và mạng hỗ trợ multicast 230.0.0.1
- Kiểm tra firewall cho UDP port 9997
- Chắc chắn `startMulticastListener()` được gọi trước khi server gửi

### 4. SSL Connection Refused
- Kiểm trap server.jks tồn tại và có đúng password
- Port 8889 không bị firewall chặn
- Chắc chắn server đang lắng nghe port 8889

---

## Files Reference

- `TcpClient.java` - UDP Buzz + Multicast listener
- `UdpDiscovery.java` - Client discovery logic
- `UdpDiscoveryServer.java` - Server discovery listener
- `MulticastAdminServer.java` - Admin notification server
- `SSLUtil.java` - SSL/TLS utilities
- `create-keystore.bat/sh` - Keystore generation scripts
- `SSL_SETUP.md` - Detailed SSL setup guide
