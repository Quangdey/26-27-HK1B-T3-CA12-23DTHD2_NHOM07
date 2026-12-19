# BAI07 – NHÓM 07 – BT01: Ứng dụng Chat Nhóm Tự Phát Hiện Thành Viên

- **Môn học**: Lập trình mạng máy tính (HUTECH – Khoa Công nghệ Thông tin)
- **Lớp**: 23DTHD2 – **Nhóm 07**
- **Đề bài**: BT01 – Ứng dụng chat nhóm tự phát hiện thành viên
- **Công nghệ**: Java SE 11+ (Swing, không dùng thư viện ngoài), Apache NetBeans, Tailscale VPN

## 1. Tham số riêng của Nhóm 07 (bắt buộc)

| Tham số | Giá trị | Công thức |
|---|---|---|
| Cổng TCP | `6070` | `6000 + 10 × 7` |
| Cổng UDP | `6071` | `6070 + 1` |
| Mã định danh đầu gói (4 byte ASCII) | `G071` | `"G" + "07" + "1"` |
| Tỉ lệ mất gói giả lập | `10%` | `5% × ((7 mod 3) + 1)` |

Mọi gói tin TCP và UDP đều bắt đầu bằng 4 byte ASCII `G071` (`47 30 37 31`). Mọi gói tin sai mã định danh đều bị loại bỏ và ghi nhật ký `[DROP-INVALID-MAGIC]`.

## 2. Yêu cầu môi trường

- **JDK**: Java SE 11 trở lên (đã biên dịch tương thích `--release 11`, chạy tốt trên JDK 11 / 17 / 21 / 25).
- **IDE**: Apache NetBeans (mở trực tiếp thư mục `BAI07-NHOM07-SRC`) hoặc biên dịch dòng lệnh bằng `build.bat` / `ant`.
- **Kết nối liên mạng (2 máy thuộc 2 mạng vật lý khác nhau)**: cài và đăng nhập cùng một Tailnet trên **Tailscale VPN** (mỗi máy được cấp IP dạng `100.x.y.z/32`).

## 3. Hướng dẫn biên dịch & chạy

### Cách 1: Mở bằng Apache NetBeans
1. Mở NetBeans → `File` → `Open Project...` → chọn thư mục `BAI07-NHOM07-SRC`.
2. Nhấn **Build Project (F11)** để tạo `dist/BAI07-NHOM07.jar`.
3. Nhấn **Run Project (F6)** để chạy ứng dụng Peer Chat (`TCP 6070`, `UDP 6071`).

### Cách 2: Chạy bằng dòng lệnh / Script Windows
```bat
:: Biên dịch và đóng gói JAR
build.bat

:: Chạy ứng dụng Peer Chat (TCP 6070, UDP 6071)
run-peer.bat

:: (Tùy chọn) Chạy UDP Registry Server độc lập (UDP 6071)
run-registry.bat
```

### Cách chạy thử 2 tiến trình trên cùng 1 máy cục bộ (chỉ để test)
```bat
java -jar dist\BAI07-NHOM07.jar --name MayA --tcp 6070 --udp 6071
java -jar dist\BAI07-NHOM07.jar --name MayB --tcp 6072 --udp 6073
```
*(Khi demo trên 2 máy thật qua Tailscale, cả 2 máy đều chạy mặc định **TCP 6070** và **UDP 6071**.)*

## 4. Hướng dẫn cấu hình cổng & Firewall (Windows)

Mở PowerShell với quyền **Administrator** trên cả 2 máy để cho phép cổng TCP `6070` và UDP `6071`:
```powershell
New-NetFirewallRule -DisplayName "HUTECH BT01 Nhom07 TCP 6070" -Direction Inbound -Protocol TCP -LocalPort 6070 -Action Allow
New-NetFirewallRule -DisplayName "HUTECH BT01 Nhom07 UDP 6071" -Direction Inbound -Protocol UDP -LocalPort 6071 -Action Allow
```

## 5. Hướng dẫn triển khai & Demo 2 máy qua Tailscale VPN

1. **Chuẩn bị 2 mạng vật lý khác nhau**:
   - Máy A: Wi-Fi (ví dụ Wi-Fi trường), chạy Tailscale → lấy IP Tailscale `100.a.b.c`.
   - Máy B: 4G / điểm phát sóng di động, chạy Tailscale → lấy IP Tailscale `100.x.y.z`.
2. **Khởi chạy ứng dụng trên 2 máy**:
   - Trên **Máy A**: chạy `run-peer.bat`, chọn IP quảng bá là IP Tailscale `100.a.b.c`, tích chọn **"Bật Registry tích hợp (UDP 6071)"**.
   - Trên **Máy B**: chạy `run-peer.bat`, chọn IP quảng bá là IP Tailscale `100.x.y.z`, nhập `100.a.b.c` vào ô **Registry IP**, cổng `6071`, bấm **Kết nối Registry**.
   - *(Hoặc chạy `run-registry.bat` trên một máy thứ 3 và cả Máy A, Máy B cùng trỏ về IP Tailscale của máy thứ 3.)*
3. **Kiểm tra các chức năng**:
   - **Tab 2 (Giao diện mạng)**: xem bảng `NetworkInterface` với IP, prefix, broadcast, phân loại `Loopback / Private / Tailscale VPN / Public`.
   - **Tab 1 (Chat 1–1 & Nhóm)**: chọn từng thành viên để chat 1–1 hoặc chọn `[# NHÓM CHUNG]` để chat nhóm qua TCP `6070`. Ngắt mạng 10 giây để kiểm chứng tự động xóa thành viên (`[PEER-TIMEOUT]`).
   - **Tab 3 (Truyền tệp & SHA-256)**: chọn tệp gửi qua TCP, theo dõi thanh tiến trình, tốc độ MB/s và kết quả đối chiếu mã `SHA-256 KHỚP ✓`.
   - **Tab 4 (Đo đạc & Kiểm thử)**: chạy các phép đo RTT/Discovery (xuất CSV trong `logs/`), thử nghiệm chứng minh Broadcast không đi qua Tailscale VPN, và bấm **"Gửi gói sai header 'XXXX'"** để kiểm chứng lọc gói sai `G071`.

## 6. Hướng dẫn đo đạc 10% mất gói bằng `clumsy` (Yêu cầu 2)

> **Lưu ý**: Khi lập bảng so sánh TCP và UDP ở mức mất gói **10%** (tỉ lệ riêng Nhóm 07), **TẮT** công tắc giả lập mất gói trong ứng dụng và dùng `clumsy` ở tầng mạng trên máy nhận:

1. Chạy `clumsy.exe` bằng quyền **Administrator**.
2. Nhập **Filter**:
   ```
   tcp.DstPort == 6070 or tcp.SrcPort == 6070 or udp.DstPort == 6071 or udp.SrcPort == 6071
   ```
3. Tích chọn **Drop**, nhập **Chance = `10.0`** (%), bấm **Start**.
4. Chạy các phép đo trong **Tab 4** (ít nhất 3 lần mỗi trường hợp: `TCP 0%`, `UDP 0%`, `TCP 10%`, `UDP 10%`). Toàn bộ file `.csv` được lưu tự động trong thư mục `logs/`.
5. Bắt gói trên **Wireshark** với filter:
   ```
   tcp.port == 6070 or udp.port == 6071
   ```
   để chụp minh chứng 4 byte `G071` đầu gói UDP và các gói `TCP Retransmission` khi bật mất gói 10%.
