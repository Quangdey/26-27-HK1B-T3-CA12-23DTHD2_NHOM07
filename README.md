# BT03 – Hệ thống phòng chat nhiều phòng (Nhóm 07)

Ứng dụng phòng chat nhiều phòng viết bằng Java (TCP đa tuyến + UDP broadcast discovery), thực hiện đúng và đủ toàn bộ **yêu cầu kỹ thuật chung (R1–R6)**, **yêu cầu cơ bản** và **yêu cầu nâng cao** của **BT03** trong đề bài *Bài 03 + Bài 06*.

---

## 1. Tham số riêng của Nhóm 07

| Tham số | Giá trị |
|---|---|
| Mã nhóm | `07` |
| Bài tập thực hiện | `BT03 – Hệ thống phòng chat nhiều phòng` (`(07 mod 5) + 1 = 3`) |
| Cổng TCP (`7000 + mã nhóm`) | `7007` |
| Cổng UDP (`8000 + mã nhóm`) | `8007` |
| Dòng chào Server (`[Gxx] <tên ứng dụng>`) | `[G07] G07` |
| Header gói tin (TCP và UDP) | `G07\|` (mọi gói tin truyền qua mạng có dạng `G07\|<nội dung>`) |
| Chuỗi UDP broadcast tìm Server | `G07\|WHERE_IS_CHAT_G07` |
| Giới hạn số người mỗi phòng | Tối đa `10` người/phòng (`Semaphore(10, true)`) |
| Lịch sử phòng gửi khi `/join` | `10` tin nhắn gần nhất |
| Phòng kiểm thử chế độ tự động | `lop` (`/auto 20`, khoảng cách `50 ms`) |

---

## 2. Cấu trúc dự án Apache NetBeans (Java with Ant)

```text
Bai03_Bai06/
├── nbproject/                       # Cấu hình dự án Apache NetBeans (Ant)
│   ├── project.xml
│   ├── project.properties           # UTF-8, JDK 17+, run.jvmargs=-Dfile.encoding=UTF-8
│   ├── build-impl.xml
│   └── configs/                     # 3 cấu hình chạy nhanh trên thanh công cụ NetBeans
│       ├── ChatClient.properties    # Chạy ChatClient (nhập IP/tên máy hoặc 'udp')
│       ├── ChatClient_UDP.properties# Chạy ChatClient với tham số 'udp'
│       └── SAFE_MODE_false.properties # Chạy ChatServer với --unsafe (Bước 6)
├── build.xml                        # Tệp Ant build của NetBeans
├── manifest.mf
├── src/
│   └── g07/
│       └── chat/
│           ├── Config.java          # Hằng số tham số Nhóm 07, header G07|, timeout, SAFE_MODE
│           ├── ChatRoom.java        # Lớp phòng chat: đồng bộ thành viên, Semaphore(10), 10 tin gần nhất
│           ├── ChatServer.java      # Server TCP đa tuyến (1 tuyến/client) + tuyến UDP discovery + log
│           ├── ClientHandler.java   # Tuyến phục vụ từng Client, giao thức UTF-8, kiểm tra header G07|
│           └── ChatClient.java      # Client 2 tuyến (nhập/gửi + nhận/in), /auto n, UDP discovery, kết nối lại
├── test/                            # Thư mục test chuẩn của NetBeans
├── build/                           # Tệp .class sau khi Clean and Build trên NetBeans
├── dist/                            # Tệp Bai03_Bai06.jar sau khi Clean and Build trên NetBeans
├── BAI03_BAI06_BaoCao_Nhom07.docx   # Báo cáo Word theo mẫu HUTECH (10 khung dán ảnh + 6 câu hỏi)
└── README.md                        # Tài liệu hướng dẫn mở trên NetBeans và demo chi tiết
```

---

## 3. Chuẩn bị môi trường trước khi demo (Ít nhất 3 máy, 2 mạng vật lý khác nhau)

### 3.1. Yêu cầu môi trường
- Cài đặt **JDK 11 trở lên** (đã kiểm thử với JDK 25) trên tất cả các máy.
- Mô hình triển khai:
  - **Máy S (Server)**: kết nối Wi-Fi trường (hoặc mạng A).
  - **Máy C1, C2 (và C3, C4 nếu có)**: kết nối 4G (mạng B – khác mạng vật lý với máy S).
  - Để các máy ở 2 mạng khác nhau thông nhau qua IP riêng/tên máy, nhóm dùng chung 1 mạng VPN (ví dụ **ZeroTier** hoặc **Tailscale**) hoặc IP công cộng.

### 3.2. Mở cổng tường lửa trên Máy S (Server – Windows)
Mở **PowerShell với quyền Administrator** trên Máy S và chạy 2 lệnh sau để cho phép kết nối TCP `7007` và UDP `8007`:

```powershell
New-NetFirewallRule -DisplayName "BT03 G07 Chat TCP 7007" -Direction Inbound -Protocol TCP -LocalPort 7007 -Action Allow
New-NetFirewallRule -DisplayName "BT03 G07 Chat UDP 8007" -Direction Inbound -Protocol UDP -LocalPort 8007 -Action Allow
```

*(Trên Linux/Ubuntu nếu bật UFW: `sudo ufw allow 7007/tcp && sudo ufw allow 8007/udp`)*

### 3.3. Cấu hình tên máy trong tệp `hosts` (phục vụ phần Nâng cao 2 – phân giải qua `InetAddress`)
Nếu không dùng tên máy VPN có sẵn (ví dụ Tailscale MagicDNS), thêm 1 dòng vào tệp `hosts` trên các máy Client:
- **Windows**: mở Notepad bằng quyền Administrator → mở `C:\Windows\System32\drivers\etc\hosts`
- **Linux/macOS**: `sudo nano /etc/hosts`

Thêm dòng (thay `<IP_MAY_SERVER>` bằng IP VPN/mạng của Máy S):
```text
<IP_MAY_SERVER>   server-g07
```

### 3.4. Thiết lập tiếng Việt UTF-8 trên Terminal Windows
Trước khi chạy `java` trên Windows, chạy lệnh thiết lập UTF-8 cho cửa sổ terminal để gõ và hiển thị tiếng Việt có dấu chính xác:

- **PowerShell:**
```powershell
chcp 65001
[Console]::InputEncoding  = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
```
- **Command Prompt (CMD):**
```cmd
chcp 65001
```

---

## 4. Mở dự án và chạy trực tiếp trên Apache NetBeans

### 4.1. Mở dự án trên NetBeans
1. Mở **Apache NetBeans IDE**.
2. Chọn **File → Open Project...** (`Ctrl + Shift + O`).
3. Chọn thư mục **`Bai03_Bai06`** (có biểu tượng tách cà phê Java màu xanh) → nhấn **Open Project**.
4. Nhấp chuột phải vào dự án `Bai03_Bai06` → chọn **Clean and Build** (`Shift + F11`) để biên dịch sang `build/classes` và tạo `dist/Bai03_Bai06.jar`.
   - Dự án đã cấu hình sẵn `source.encoding=UTF-8` và `run.jvmargs=-Dfile.encoding=UTF-8` nên tiếng Việt hoạt động ngay trong cửa sổ **Output** của NetBeans.

### 4.2. Các cách chạy nhanh trong NetBeans
- **Cách 1 – Dùng cấu hình có sẵn (Run Configuration dropdown trên thanh công cụ NetBeans):**
  - `<default config>` → nhấn **Run (`F6`)**: chạy **`ChatServer` (`SAFE_MODE = true`)**.
  - `SAFE_MODE_false` → nhấn **Run (`F6`)**: chạy **`ChatServer --unsafe` (`SAFE_MODE = false`)** cho Bước 6.
  - `ChatClient` → nhấn **Run (`F6`)**: chạy **`ChatClient`** (nhập `udp` hoặc IP/tên máy Server ngay trong cửa sổ Output).
  - `ChatClient_UDP` → nhấn **Run (`F6`)**: chạy **`ChatClient udp`** (thử UDP broadcast `G07|WHERE_IS_CHAT_G07` ngay).
- **Cách 2 – Chạy trực tiếp từng tệp (`Shift + F6`):**
  - Nhấp chuột phải `src/g07/chat/ChatServer.java` → **Run File (`Shift + F6`)**.
  - Nhấp chuột phải `src/g07/chat/ChatClient.java` → **Run File (`Shift + F6`)**.
- *(Tùy chọn chạy ngoài terminal bằng tệp JAR do NetBeans đóng gói):*
  ```powershell
  # Chạy Server (SAFE_MODE = true)
  java -Dfile.encoding=UTF-8 -jar dist\Bai03_Bai06.jar
  # Chạy Server (SAFE_MODE = false)
  java -Dfile.encoding=UTF-8 -jar dist\Bai03_Bai06.jar --unsafe
  # Chạy Client kết nối theo IP/tên máy
  java -Dfile.encoding=UTF-8 -cp dist\Bai03_Bai06.jar g07.chat.ChatClient <IP_hoặc_tên_máy_Server> 7007
  # Chạy Client tìm Server bằng UDP broadcast
  java -Dfile.encoding=UTF-8 -cp dist\Bai03_Bai06.jar g07.chat.ChatClient udp
  ```
   
---

## 5. Bảng lệnh giao thức hỗ trợ

> **Đóng gói gói tin (Wire Format):** Mọi gói tin gửi đi qua mạng (cả TCP hai chiều và UDP discovery) đều được chương trình tự động gắn header bắt buộc **`G07|`** ở đầu gói tin (`G07|<lệnh hoặc phản hồi>`, mã hóa UTF-8). Server và Client sẽ kiểm tra header `G07|` khi nhận và từ chối/bỏ qua gói tin sai header.

| Lệnh | Mô tả | Phản hồi / Kết quả |
|---|---|---|
| `/nick <tên>` | Đặt tên người dùng (không trùng, không chứa khoảng trắng) | `OK Đã đặt tên: <tên>` hoặc `ERR tên đã tồn tại` |
| `/rooms` | Xem danh sách phòng và số thành viên | `ROOMS <phòng>(<số>) ...` |
| `/join <phòng>` | Vào phòng (tạo mới nếu chưa có, tối đa 10 người); tự rời phòng cũ; nhận lại tối đa 10 tin gần nhất | `OK Đã vào phòng <phòng>` + `HISTORY ...` + thông báo cả phòng |
| `<nội dung>` | Gửi tin nhắn văn bản UTF-8 tới mọi thành viên trong phòng hiện tại | `[<phòng>] <tên>: <nội dung>` |
| `/who` | Liệt kê thành viên đang ở trong phòng hiện tại | `WHO <phòng>(<số>/10): <tên1>, <tên2>, ...` |
| `/whois <tên>` | Xem IP, tên máy, cổng và phòng của một người (từ `Socket`/`InetAddress`) | `WHOIS <tên> \| IP=... \| Host=... \| Port=... \| Room=...` |
| `/pm <tên> <nội dung>` | *(Nâng cao)* Gửi tin nhắn riêng tới một thành viên | Người nhận thấy `[PM từ <tên>] ...`, người gửi thấy `OK [PM tới <tên>] ...` |
| `/auto <n>` | Chế độ tự động trên Client: gửi `n` tin liên tiếp cách nhau `50 ms`, tự đếm và kiểm tra thứ tự tin nhận từ các máy khác | In bảng `KẾT QUẢ THỐNG KÊ /auto` |
| `/leave` | Rời phòng hiện tại (Server tự xóa phòng nếu trống) | `OK Đã rời phòng <phòng>` |
| `/quit` | Thoát phiên chat | `BYE` |

---

## 6. Hướng dẫn Demo chi tiết từng bước

> **Lưu ý chụp ảnh báo cáo:** Sau mỗi bước, chụp ảnh màn hình cửa sổ **Server** và các **Client** (thấy rõ dòng lệnh, tên tuyến `[Thread=...]`, IP khác nhau của từng máy) rồi chèn vào mục **1.1** trong file `BAI03_BAI06_BaoCao_Nhom07.docx`.

### Bước 0 – Kiểm tra mạng trên từng máy (Ảnh minh chứng: Hình 1)
1. Trên **Máy S (Server)** và **từng máy Client (C1, C2, ...)**:
   - Windows: chạy `ipconfig`
   - Linux/macOS: chạy `ifconfig` hoặc `ip addr`
   - Chỉ ra IP máy Server (mạng Wi-Fi / VPN) và ít nhất 2 máy Client thuộc mạng khác (4G / VPN), **không dùng `127.0.0.1`**.
2. Trên **các máy Client**, chạy kiểm tra kết nối tới Server:
   ```powershell
   ping <IP_hoặc_tên_máy_Server>
   tracert <IP_hoặc_tên_máy_Server>
   ```
   *(Linux/macOS dùng `traceroute` thay cho `tracert`)*
3. **Kết quả cần chỉ ra:** `ping` và `tracert` tới máy Server thành công qua VPN/Internet.

---

### Bước 1 – Khởi động Server (`SAFE_MODE = true`), đặt tên, vào cùng phòng & chat tiếng Việt UTF-8 (Ảnh minh chứng: Hình 2)
1. Trên **Máy S**, chạy `ChatServer` trong NetBeans (chọn `<default config>` rồi nhấn **`F6`**, hoặc chuột phải `ChatServer.java` → **Run File**; hoặc chạy `java -Dfile.encoding=UTF-8 -jar dist\Bai03_Bai06.jar`):
   - Kiểm tra màn hình Server in ra:
     - Dòng chào: `[G07] G07`
     - `Cổng TCP : 7007`, `Cổng UDP : 8007`, `Header gói : G07|`, `SAFE_MODE : true`
     - Các địa chỉ IPv4 của máy Server.
2. Trên **từng máy Client (C1, C2, C3...)**, chạy `ChatClient` trong NetBeans (chọn cấu hình `ChatClient` → **`F6`**, hoặc chuột phải `ChatClient.java` → **Run File**, sau đó nhập `<IP_hoặc_tên_máy_Server>` tại cửa sổ Output; hoặc chạy qua JAR `java -Dfile.encoding=UTF-8 -cp dist\Bai03_Bai06.jar g07.chat.ChatClient <IP_hoặc_tên_máy_Server> 7007`):
   - Chỉ ra trên mỗi Client:
     - Nhận dòng chào `[G07] G07`.
     - In `Địa chỉ cục bộ Client (Socket.getLocalAddress())` và `Địa chỉ Server đã phân giải (InetAddress)`.
3. Thử kiểm tra tên trùng và chat tiếng Việt có dấu:
   - Máy C1 gõ: `/nick An` → `OK Đã đặt tên: An`
   - Máy C2 thử gõ trùng: `/nick An` → `ERR tên đã tồn tại` → sau đó gõ `/nick Binh`
   - Máy C3 (nếu có) gõ: `/nick Cuong`
   - Tất cả các máy gõ: `/join lop`
   - Các máy gửi tin nhắn tiếng Việt có dấu, ví dụ: `Xin chào cả lớp! Nhóm 07 kiểm thử UTF-8 tiếng Việt.`
4. **Kết quả cần chỉ ra:** Tin nhắn tiếng Việt hiển thị đúng dấu trên mọi máy; log Server ghi thời điểm, tên tuyến (`Client-1-...`, `Client-2-...`), IP và cổng từng máy.

---

### Bước 2 – Chuyển phòng và tự động xóa phòng trống (Ảnh minh chứng: Hình 3)
1. Trên **Máy C2 (`Binh`)**, chuyển sang phòng mới:
   ```text
   /join phongB
   ```
2. Trên **Máy C1 (`An`)**, xem danh sách phòng:
   ```text
   /rooms
   ```
   - Thấy phòng `lop` giảm số thành viên và xuất hiện `phongB(1)`.
3. Trên **Máy C2 (`Binh`)**, rời `phongB` (hoặc quay lại `lop`):
   ```text
   /leave
   ```
4. Trên **Máy C1 (`An`)**, gõ lại `/rooms`:
   - `phongB` đã tự động biến mất vì không còn thành viên nào.
   - Log Server in dòng: `Phòng 'phongB' trống -> đã tự động xóa phòng`.

---

### Bước 3 – Kiểm tra thành viên `/who` và thông tin `InetAddress` bằng `/whois` (Ảnh minh chứng: Hình 4)
1. Đảm bảo C2 đã vào lại phòng (`lop`) cùng C1: `/join lop`.
2. Trên **Máy C1**, gõ:
   ```text
   /who
   /whois Binh
   ```
3. **Kết quả cần chỉ ra:**
   - `/who` liệt kê danh sách thành viên trong phòng `lop`.
   - `/whois Binh` hiển thị rõ `IP=... | Host=... | Port=... | Room=lop` với IP thuộc mạng khác máy S (hoặc IP VPN), lấy trực tiếp từ `Socket` / `InetAddress`.

---

### Bước 4 – Chế độ tự động `/auto 20` trong phòng `"lop"` (Ảnh minh chứng: Hình 5)
1. Tất cả các máy Client đảm bảo đang ở chung trong phòng `"lop"` (`/join lop`).
2. Các thành viên cùng gõ sẵn lệnh sau và **nhấn Enter đồng thời theo hiệu lệnh 3 – 2 – 1**:
   ```text
   /auto 20
   ```
3. Chờ khoảng 3–4 giây để tất cả máy gửi xong (20 tin × 50 ms = 1 giây) và tự tổng hợp thống kê.
4. **Kết quả cần chỉ ra:**
   - Mỗi Client tự in bảng `KẾT QUẢ THỐNG KÊ /auto`:
     - Nếu có 2 máy Client: mỗi máy nhận đủ `20 × (2 - 1) = 20` tin, thứ tự `ĐÚNG THỨ TỰ (1..20)`.
     - Nếu có 3 máy Client: mỗi máy nhận đủ `20 × (3 - 1) = 40` tin (20 tin từ mỗi máy khác), thứ tự `ĐÚNG THỨ TỰ (1..20)`.
     - Dòng cuối báo: `ĐÁNH GIÁ: ĐỦ TIN VÀ ĐÚNG THỨ TỰ TỪNG NGƯỜI GỬI.`
   - Log Server có tên tuyến riêng cho từng Client (`Client-1-...`, `Client-2-...`) và IP các máy khác mạng.

---

### Bước 5 – Xử lý mất mạng / thoát đột ngột và kết nối lại (Ảnh minh chứng: Hình 6)
1. Chọn **1 máy Client (ví dụ C2)** thực hiện 1 trong 2 cách:
   - **Cách A (tắt mạng thật):** Tắt 4G hoặc tắt VPN trên máy C2. (Trong vòng ~8–13 giây, cơ chế `setSoTimeout` + keepalive của Server sẽ phát hiện mất kết nối; phía Client cũng tự báo mất kết nối sau timeout).
   - **Cách B (đóng đột ngột):** Nhấn `Ctrl + C` hoặc tắt nóng cửa sổ terminal của C2 (Server phát hiện ngay lập tức qua `readLine() == null` / `IOException`).
2. **Kết quả cần chỉ ra:**
   - Log Server ghi rõ sự kiện phát hiện ngắt kết nối, dọn dẹp socket, xóa C2 khỏi phòng và danh sách nick.
   - Các máy còn lại (C1, C3) nhận thông báo trong phòng rằng `Binh` đã thoát/mất kết nối.
   - Máy C1 vẫn gửi và nhận tin bình thường → **Server không dừng, tiếp tục phục vụ các Client khác**.
3. Nếu dùng Cách A: bật lại 4G/VPN trên C2, nhấn `Enter` và chọn `y` tại dấu nhắc kết nối lại trên Client để chứng minh Client báo rõ mất kết nối và cho phép kết nối lại (R6).

---

### Bước 6 – Chứng minh lỗi khi `SAFE_MODE = false` (Ảnh minh chứng: Hình 7)
1. Trên **Máy S**, nhấn nút **Stop** (hình vuông đỏ) trong cửa sổ Output của NetBeans để dừng Server cũ, sau đó chọn cấu hình **`SAFE_MODE_false`** trên thanh công cụ NetBeans và nhấn **`F6`** (hoặc chạy `java -Dfile.encoding=UTF-8 -jar dist\Bai03_Bai06.jar --unsafe`):
   - Kiểm tra banner Server hiển thị: `SAFE_MODE : false`.
2. Các máy Client kết nối lại, đặt tên (`/nick ...`) và cùng vào phòng `lop` (`/join lop`).
3. Phân công chạy đồng thời:
   - **Các máy C1, C2** cùng gõ `/auto 20` (có thể gõ `/auto 30` để kéo dài cửa sổ giao tranh).
   - **Cùng lúc đó, 1 thành viên khác (C3)** gõ liên tục luân phiên `/leave` và `/join lop` (nhấn mũi tên lên + Enter thật nhanh nhiều lần).
4. **Kết quả cần chỉ ra:**
   - Trên log Server xuất hiện dòng lỗi màu/cảnh báo:
     `[UNSAFE_MODE ERROR] ConcurrentModificationException khi duyệt gửi tin phòng 'lop': java.util.ConcurrentModificationException`
   - Trên Client thống kê `/auto` có thể báo **thiếu tin nhắn** (`PHÁT HIỆN THIẾU TIN HOẶC SAI THỨ TỰ!`).
5. Sau khi chụp ảnh xong, khởi động lại Server về chế độ mặc định (`SAFE_MODE = true`) để demo các mục Nâng cao.

---

### Nâng cao 1 – Tin nhắn riêng `/pm` và lịch sử 10 tin gần nhất khi vào phòng (Ảnh minh chứng: Hình 8)
1. Đảm bảo Server đang chạy ở `SAFE_MODE = true`.
2. **Kiểm thử `/pm`:**
   - Trên C1 (`An`), gõ: `/pm Binh Tin nhắn riêng chỉ Bình thấy`
   - Chỉ ra: C2 (`Binh`) nhận `[PM từ An] Tin nhắn riêng chỉ Bình thấy`, C1 nhận `OK [PM tới Binh] ...`, còn C3 (`Cuong`) **không thấy tin nhắn này**.
3. **Kiểm thử 10 tin gần nhất:**
   - C1 đang trong phòng `lop` gửi ít nhất 12 tin nhắn (ví dụ gõ nhanh `Tin 1`..`Tin 12` hoặc chạy `/auto 12`).
   - Một thành viên mới (ví dụ C3 chưa ở trong `lop`, hoặc `/leave` rồi `/join lop`) gõ `/join lop`.
   - Chỉ ra: C3 tự động nhận ngay khối `HISTORY --- 10 tin gần nhất của phòng lop ---` chứa đúng 10 tin mới nhất (từ tin thứ 3 đến tin thứ 12).

---

### Nâng cao 2 – Tìm Server bằng UDP broadcast `"G07|WHERE_IS_CHAT_G07"` và khắc phục bằng `InetAddress` (Ảnh minh chứng: Hình 9)
1. **Trường hợp 1 – Client CÙNG mạng LAN với Server (thành công):**
   - Trên máy cùng Wi-Fi/LAN với Máy S, chọn cấu hình **`ChatClient_UDP`** trong NetBeans và nhấn **`F6`** (hoặc chạy `ChatClient` rồi gõ `udp`; hoặc `java -Dfile.encoding=UTF-8 -cp dist\Bai03_Bai06.jar g07.chat.ChatClient udp`).
   - Chỉ ra: Client gửi gói `"G07|WHERE_IS_CHAT_G07"` tới cổng UDP `8007`, Server log nhận gói UDP và phản hồi `G07|[G07] G07 TCP=7007`; Client in `[UDP Discovery] THÀNH CÔNG!` và tự động kết nối TCP.
2. **Trường hợp 2 – Client KHÁC mạng với Server (máy dùng 4G – thất bại):**
   - Trên máy Client dùng 4G (khác mạng vật lý với máy S), chạy **`ChatClient_UDP`** (`F6`) tương tự.
   - Chỉ ra: Sau `3000 ms` (`setSoTimeout`), Client báo `[UDP Discovery] THẤT BẠI (timeout 3000 ms)` vì router không chuyển tiếp gói UDP broadcast giữa 2 mạng khác nhau.
3. **Khắc phục bằng kết nối theo tên máy (`InetAddress`):**
   - Ngay tại dấu nhắc tiếp theo trong cửa sổ Output của NetBeans, nhập tên máy đã khai báo trong VPN hoặc tệp `hosts` (ví dụ `server-g07`) và nhấn Enter.
   - Chỉ ra: Client phân giải tên máy thành IP bằng `InetAddress.getByName("server-g07")` và kết nối TCP thành công qua 2 mạng khác nhau.

---

### Nâng cao 3 – Giới hạn tối đa 10 người/phòng bằng `Semaphore` (Ảnh minh chứng: Hình 10)
1. Các thành viên mở tổng cộng **11 cửa sổ Client** (có thể mở nhiều cửa sổ trên các máy Client) kết nối tới Server, đặt tên lần lượt `/nick U1` … `/nick U11`.
2. Cho 10 Client đầu tiên (`U1`..`U10`) lần lượt vào cùng một phòng: `/join test10` → cả 10 đều nhận `OK Đã vào phòng test10` (thấy bộ đếm lên `10/10`).
3. Client thứ 11 (`U11`) gõ `/join test10`:
   - **Kết quả cần chỉ ra:** Server từ chối bằng `Semaphore.tryAcquire()` và trả về `ERR Phòng test10 đã đầy (tối đa 10 người)`.
4. Cho 1 người (ví dụ `U1`) gõ `/leave`, rồi `U11` gõ lại `/join test10`:
   - `Semaphore.release()` đã trả lại 1 slot nên `U11` vào phòng thành công (`OK Đã vào phòng test10`).

---

## 7. Xử lý sự cố thường gặp khi demo

- **Client khác mạng không kết nối được / timeout:** Kiểm tra đã mở tường lửa TCP `7007` và UDP `8007` trên máy Server chưa (Mục 3.2), kiểm tra `ping` tới IP VPN của máy Server trước.
- **Lỗi `Address already in use: bind` khi khởi động lại Server:** Đảm bảo cửa sổ Server cũ đã tắt hoàn toàn (nhấn `Ctrl + C` ở cửa sổ Server trước khi chạy lại).
- **Lỗi font tiếng Việt trên Windows:** Chạy đủ 3 dòng cấu hình UTF-8 ở Mục 3.4 và luôn truyền cờ `-Dfile.encoding=UTF-8` khi chạy `java`.
- **UDP broadcast không nhận được dù cùng Wi-Fi trường:** Một số mạng Wi-Fi công cộng của trường bật chế độ *Client Isolation* (chặn giao tiếp trực tiếp giữa các máy cùng Wi-Fi). Khi đó có thể thử bước "cùng mạng" bằng cách phát điểm phát sóng di động (Hotspot) từ điện thoại cho 2 máy nối chung 1 mạng LAN, hoặc dùng mạng L2 của ZeroTier.
