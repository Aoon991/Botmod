# Bot Mod (Fabric, Minecraft Java 26.4.1)

## A. Tạo file .jar (không cần cài công cụ lập trình)
1. Giải nén file zip. Đăng ký tài khoản miễn phí tại github.com.
2. Cài GitHub Desktop (desktop.github.com), đăng nhập.
3. File > New repository, đặt tên `botmod`, bấm Create. Chép TOÀN BỘ nội dung đã giải nén
   (gồm cả thư mục ẩn `.github`; Windows: View > Show > Hidden items) vào thư mục repository đó.
4. Bấm "Commit to main", rồi "Publish repository".
5. Trên trang web repository, mở tab Actions, chờ lượt "build".
   - Dấu xanh: mở lượt đó, tải "botmod-jar" ở mục Artifacts, giải nén lấy `botmod-0.3.0.jar`.
   - Dấu đỏ: mở bước bị lỗi, sao chép các dòng lỗi và gửi lại cho Claude.

## B. Cài vào game
1. Tải Fabric Installer tại fabricmc.net/use, chọn Minecraft 26.4.1, bấm Install.
2. Tải Fabric API bản cho 26.4.1 (modrinth.com/mod/fabric-api), bản 0.169.3 trở lên.
3. Bỏ 2 file .jar (Fabric API và botmod) vào thư mục `mods`
   (Windows: nhấn Win+R, gõ %appdata%\.minecraft, tạo thư mục mods nếu chưa có).
4. Trong launcher chọn cấu hình "fabric-loader-26.4.1". Nên thử ở một thế giới MỚI trước.

## C. Lệnh (gõ trong khung chat, bắt đầu bằng !bot)
| Lệnh | Tác dụng |
|---|---|
| !bot tao An_1 | Tạo bot |
| !bot danhsach | Xem việc, máu, vị trí |
| !bot khuvuc An_1 x1 y1 z1 x2 y2 z2 | Khu vực khai thác (2 góc đối diện của hộp) |
| !bot thuthap An_1 go 20 | go, da, dat, cat |
| !bot dao An_1 sat 10 | than, sat, dong, vang, kimcuong, redstone, lapis, ngocluc, tatca |
| !bot kho An_1 | Nhìn vào rương/thùng gỗ để thêm vào kho (làm nhiều lần được) |
| !bot kho An_1 x1 y1 z1 x2 y2 z2 | Thêm mọi rương, thùng gỗ trong vùng |
| !bot kho tatca ... | Áp dụng kho cho mọi bot đang có |
| !bot kho An_1 xoa | Xóa kho |
| !bot khaithac An_1 diamond_ore 10 | Chỉ khai thác loại khối này (ghi được nhiều loại) |
| !bot khaithac An_1 nhin 30 | Khai thác loại khối bạn đang nhìn |
| !bot cat An_1 | Đi cất đồ |
| !bot dua An_1 | Đưa vật đang cầm cho bot |
| !bot tui An_1 | Xem túi đồ |
| !bot den An_1 | Dịch chuyển bot đến chỗ bạn |
| !bot dung An_1 / !bot xoa An_1 | Dừng việc / cho bot rời đi |

## Cách lấy tọa độ
Nhấn F3 (hoặc nhìn vào một khối, đọc "Targeted Block"). Lấy 2 góc đối diện: một góc thấp và một góc cao.
Ví dụ: !bot khuvuc An_1 100 40 200 130 80 230 (tối đa 500000 khối).
Đứng trong khu vực rồi gõ !bot den An_1 để đưa bot tới đó.

## Khu vực và an toàn
- Chưa đặt khu vực thì bot không đào. Bot chỉ phá và đặt khối bên trong khu vực.
- Lệnh go, da, dat, cat vẫn phá khối đúng loại nằm TRONG khu vực, kể cả khối bạn xây. Đừng để công trình trong đó.
- Bot bịt nước, dung nham sát ô đang đào và bắc khối qua khoảng trống. Cần đá cuội hoặc đất trong túi
  (đưa sẵn một chồng bằng !bot dua).
- Đây là biện pháp giảm rủi ro, bot vẫn có thể chết vì quái, rơi hay dung nham chảy.

## Giới hạn
- Không bơi, không xây cột. Ván bot tự chế là ván sồi.
- Bot "nhìn xuyên" được đá để tìm quặng.
- Thoát game thì phải tạo lại bot (cùng tên để giữ túi đồ), đặt lại khu vực và thùng.
- Ai trên server cũng dùng được lệnh !bot.

## Kho và túi đồ
- Còn 3 ô trống trở xuống, bot đi cất rồi quay lại làm tiếp.
- Bot giữ lại: công cụ còn tốt, bàn chế tạo, tối đa 32 khối để bắc cầu, 8 gỗ, 16 ván, 8 gậy, 16 đồ ăn.
- Đặt kho gần khu vực khai thác, cùng một thế giới.
- Tên khối là tên tiếng Anh: oak_log, stone, iron_ore... (nhấn F3, nhìn vào khối để xem).
