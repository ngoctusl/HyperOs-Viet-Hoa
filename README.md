# HyperOS 4 Việt Hoá - DNT (Không Root)

Ứng dụng Android Kotlin thuần giúp Việt hoá tối đa **HyperOS 4 ROM China (Android 17)** mà **không cần Unlock Bootloader hay Root máy**.

## Tính năng chính

1. **Ép Locale Hệ thống `vi-VN` qua Shizuku (UserService AIDL chuẩn API 13.1.5)**
   - Đổi `system_locales` sang `vi-VN` chỉ với 1 chạm, giúp toàn bộ ứng dụng CH Play, Google, mạng xã hội, ngân hàng và các thành phần AOSP hiển thị Tiếng Việt gốc.
   - Có nút khôi phục `en-US` bất cứ lúc nào.
2. **Lớp Phủ Dịch Trực Tiếp Giao Diện Hệ Thống (Offline 100%)**
   - Sử dụng `AccessibilityService` + `TYPE_ACCESSIBILITY_OVERLAY` (chạm xuyên 100%, tự khớp Dark/Light Mode của HyperOS 4, tự ẩn tạm khi cuộn để tránh bóng mờ).
   - Tích hợp sẵn **từ điển Offline chuẩn HyperOS 4** (cả tiếng Trung & tiếng Anh: Cài đặt, Trung tâm điều khiển, HyperIsland, Soft Light Glass, Bảo mật, Pin, Tuỳ chọn nhà phát triển, Trình cài đặt gói...).
   - Cho phép tự thêm/sửa/xoá và Nhập/Xuất JSON từ điển tuỳ chỉnh ngay trong app.
   - Tích hợp **Quick Settings Tile** (`Việt hoá OS 4`) để bật/tắt dịch nhanh 1 chạm trên Trung tâm điều khiển.
3. **Dọn App Rác China ROM An Toàn**
   - Danh sách 33 gói bloatware nội địa Trung Quốc phân loại theo mức độ an toàn.
   - Gỡ qua `pm uninstall -k --user 0` (không động phân vùng hệ thống, không bao giờ bootloop) và hỗ trợ nút **Khôi phục** (`cmd package install-existing`) 1 chạm.

## Cách build APK tự động trên GitHub Actions

1. Giải nén `HyperOS4-VietHoa-DNT.zip` và push lên repo GitHub mới của bạn.
2. GitHub Actions (`.github/workflows/build.yml`) sẽ tự động chạy, tạo keystore ký APK release và xuất file `HyperOS4-VietHoa-DNT-v1.0.0.apk` trong mục **Releases** và **Artifacts**.

## Hướng dẫn cài đặt trên máy HyperOS 4 China ROM

1. Cài đặt **Shizuku** (bản GitHub v13.6.0+), bật **Tuỳ chọn nhà phát triển** → bật **Gỡ lỗi USB**, **Gỡ lỗi USB (Cài đặt bảo mật)** và **Gỡ lỗi không dây** (đổi Kiểu thông báo sang **Android** để nhập mã 6 số ghép nối Shizuku).
2. Mở **HyperOS 4 Việt Hoá** → **Kết nối Shizuku** → bấm **Ép Tiếng Việt (vi-VN)**.
3. Bấm **Mở Trợ năng** → **Ứng dụng đã tải xuống** → bật **HyperOS 4 Việt Hoá (Lớp phủ Offline)**.
4. Trong Cài đặt ứng dụng của HyperOS, bật **Tự khởi chạy**, chọn **Pin → Không hạn chế**, và **khoá app trong Đa nhiệm** để dịch vụ chạy ổn định.
