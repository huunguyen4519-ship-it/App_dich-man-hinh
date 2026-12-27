# LiveTranslate

App Android dịch trực tiếp chữ trên màn hình (Anh → Việt).

Luồng: chụp màn hình (MediaProjection) → nhận dạng chữ (ML Kit OCR) → dịch trên máy (ML Kit Translate) → vẽ bản dịch đè lên chữ gốc.

## Cách chạy

1. Mở project trong Android Studio, chạy trên thiết bị Android 10 trở lên.
2. Bấm **Bắt đầu dịch màn hình**. Cấp quyền **Hiển thị trên ứng dụng khác** nếu được hỏi.
3. Bấm lại nút và chọn **Bắt đầu ngay** khi hệ thống hỏi quyền ghi màn hình.
4. Mở app cần dịch. Để dừng, kéo thanh thông báo và bấm **Dừng**.

## Giới hạn

- Lần đầu cần internet để tải model dịch, sau đó dịch offline.
- Chỉ đọc chữ Latin.
- Độ trễ khoảng 1–2 giây.
- App có chặn chụp màn hình (FLAG_SECURE) sẽ không dịch được.
- Chưa được biên dịch/kiểm thử trên thiết bị thật.
