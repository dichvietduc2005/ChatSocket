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

Client gửi `DISCOVER chat <nonce>` đến `239.1.2.4:16001` (TTL 1). Server chờ ngẫu nhiên 0–300 ms và phản hồi unicast `SERVICE chat <port> <nonce>` về cổng nguồn của client. `<port>` là cổng TLS server đã bind. Nonce gồm 32 ký tự hex và được tạo mới cho mỗi lượt tìm.

Client thu thập phản hồi trong 900 ms, bỏ qua nonce sai, gói sai định dạng và địa chỉ IP/cổng trùng. Mỗi client gửi tối đa một yêu cầu mỗi 5 giây. Server xử lý tối đa 64 yêu cầu trong một cửa sổ một giây, với tối đa 8 yêu cầu trên mỗi IP và 128 phản hồi đang chờ. Màn hình liệt kê địa chỉ tìm được để người dùng chọn. Client xác thực chứng chỉ TLS đã được cấp tin cậy trước khi gửi thông tin đăng nhập.

- Đặt `CHAT_DISCOVERY_MODE=broadcast` trên client để gửi broadcast. Server nhận multicast và broadcast trên UDP `16001`.
- Đặt `CHAT_LAN_IP` thành IPv4 cục bộ của card cần dùng nếu máy có nhiều card mạng. Giá trị dùng chung cho discovery và multicast thông báo.

### Nâng cấp client và server cùng lúc

KAN-210 yêu cầu UDP `16001` và nhóm `239.1.2.4`. Bản mới thay giao thức broadcast cổng `9999` bằng khung có nonce. Client và server cũ không thể tự tìm thấy phiên bản mới. Nâng cấp đồng thời cả hai phía, cho phép UDP `16001` trên mạng thử nghiệm và dùng bản mới cho tất cả client nhận thông báo. Các gói thông báo HMAC từ bản cũ cũng phải được thay bằng phiên bản ký Ed25519.

---

## 3. Thông báo khẩn cấp qua Multicast (KAN-209)

Server phát đến `230.0.0.1:9997`. Khung `CSA2` gồm UUID, timestamp UTC theo mili giây, nội dung UTF-8 và chữ ký Ed25519. Mạng LAN có thể chứa bên gửi không tin cậy, kể cả máy đã cài client. Chỉ server giữ khóa ký riêng. Client nhận khóa công khai từ người quản trị qua kênh đáng tin cậy, nên việc sở hữu client không cấp quyền ký.

Tạo cặp khóa trên server sau khi biên dịch:

```powershell
java -cp target/classes com.chat.common.crypto.AdminSigningKeys admin-private.pk8 admin-public.der
$env:CHAT_ADMIN_PRIVATE_KEY_FILE = (Resolve-Path .\admin-private.pk8).Path
$env:CHAT_ADMIN_MULTICAST_TTL = '1'
chcp 65001
```

Giới hạn quyền đọc tệp `admin-private.pk8` cho tài khoản chạy server. Cấp `admin-public.der` cho client, rồi đặt biến sau trong terminal của từng client:

```powershell
$env:CHAT_ADMIN_PUBLIC_KEY_FILE = (Resolve-Path .\admin-public.der).Path
```

Client kiểm tra chữ ký trước khi xét UUID. Cửa sổ timestamp chấp nhận tối đa 30 giây trong quá khứ và 5 giây trong tương lai. Client lưu tối đa 1.024 UUID đã xác thực, kể cả tin bị giới hạn hiển thị. Cache giữ nguyên khi khởi động lại listener trong cùng phiên ứng dụng. Khi tiến trình client khởi động lại, cache bắt đầu trống và giới hạn timestamp tiếp tục áp dụng. Client đồng bộ đồng hồ và hiển thị tối đa một tin mỗi giây.

Server mặc định dùng TTL 1. Chạy server ở chế độ đầy đủ và gõ thông báo tiếng Việt vào console. Thông báo hợp lệ sẽ hiện trong giao diện chat. Để thử TTL 4, dừng server, đặt `CHAT_ADMIN_MULTICAST_TTL=4` rồi khởi động lại. Wireshark dùng bộ lọc hiển thị `ip.dst == 230.0.0.1 && udp.dstport == 9997`. Kiểm tra trường `ip.ttl`.

---

## 4. Xác thực server qua TLS

Chạy `.\create-keystore.ps1` trên server Windows hoặc `./create-keystore.sh` trên Linux/macOS. Phân phối `client-truststore.jks` của đúng server qua kênh đáng tin cậy. Giữ `server.jks` trên server. Cả hai giao diện JavaFX luôn dùng TLS cho mọi cổng, kể cả cổng nhập thủ công.

Client kiểm tra chứng chỉ lá khớp chính xác một chứng chỉ server được cài sẵn trong truststore và kiểm tra thời hạn của chứng chỉ. Chứng chỉ đã ghim xác định server kể cả khi discovery trả về địa chỉ IP động. Khi thay chứng chỉ server, cấp bản truststore mới trước khi client kết nối. Một truststore có thể chứa chứng chỉ lá của nhiều server được phê duyệt.

- `CHAT_TRUSTSTORE` mặc định là `client-truststore.jks` trong thư mục chạy.
- `CHAT_TRUSTSTORE_PASSWORD` mặc định là `changeme` cho bộ chứng chỉ demo.
- Kết nối TCP và đọc dữ liệu trong bắt tay TLS có thời gian chờ 5 giây.

### Kiểm thử

Chạy `mvn test` sau khi tạo keystore và truststore. Bộ test tự động kiểm tra discovery multicast/broadcast, nonce, giới hạn lưu lượng, chứng chỉ không tin cậy, replay, vòng đời JavaFX/socket, rollback và chế độ Fixed/Virtual. CI chạy Java 21 trên Windows và Ubuntu. Phép đo TTL và thời gian hiển thị trên Windows qua Wireshark là kiểm thử thực nghiệm riêng.

---

## Network Configuration Summary

| Feature | Protocol | Port | Address |
|---------|----------|------|---------|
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
- Kiểm tra khóa công khai đúng cặp với khóa ký của server, đồng bộ đồng hồ và kiểm tra mạng multicast 230.0.0.1
- Kiểm tra firewall cho UDP port 9997
- Chắc chắn `startMulticastListener()` được gọi trước khi server gửi

### 4. SSL Connection Refused
- Kiểm tra server.jks, truststore của client và chứng chỉ server đã được ghim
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
- `AdminSigningKeys.java` - Tạo và đọc khóa ký thông báo
