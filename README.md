# LiveTranslate

App Android dịch trực tiếp chữ trên màn hình (mặc định Anh → Việt) bằng **Gemini API**.

## Cách hoạt động

1. Chụp màn hình bằng MediaProjection (chỉ khi người dùng cấp quyền).
2. Khi màn hình thay đổi, gửi ảnh lên Gemini để đọc chữ, dịch và lấy vị trí từng khối chữ.
3. Vẽ bản dịch thành overlay nổi đè lên chữ gốc. Overlay không nhận chạm nên vẫn dùng được app bên dưới.

## Cài đặt

1. Lấy API key miễn phí tại https://aistudio.google.com/apikey
2. Mở project bằng Android Studio (Ladybug trở lên) và chạy trên thiết bị Android 10+.
3. Dán API key, bấm **Lưu cài đặt**, rồi bấm **Bắt đầu dịch**.
4. Cho phép **hiển thị trên ứng dụng khác** và **ghi màn hình** khi được hỏi.

Model mặc định là `gemini-3.8-flash`. Có thể đổi trong ô Model. Nếu gặp lỗi HTTP 404, model đó không còn được hỗ trợ hoặc chưa có quyền dùng, hãy thử model khác (ví dụ `gemini-3.6-flash`).

## Lưu ý

- API key được lưu trong SharedPreferences của máy. Không chia sẻ máy hoặc APK đã gắn key.
- Gemini có giới hạn số lượt gọi theo gói. App chỉ gọi khi màn hình đổi, nhưng nên dùng trên màn hình ít thay đổi.
- Độ trễ thường khoảng 1–3 giây tuỳ mạng và model.
- App có chặn chụp màn hình (FLAG_SECURE) sẽ không dịch được.
- Cần internet liên tục (không có chế độ offline trong phiên bản này).
