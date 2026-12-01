# Bài làm CinemaBox – Database + Backend

Họ tên: Đoàn Mạnh Duy
Mã sinh viên: 101009
Lớp: K24-CNTT4

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [X] I1  - [X] I2  - [X] I3  - [] Endpoint GET /api/movies/{id}/showtimes
- [X] F1  - [X] F2  - [X] F3  - [] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Dùng khoá bi quan cấp dòng `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) trên bản ghi `showtimes` qua `ShowtimeRepository.findByIdForUpdate` trong cùng `@Transactional`, kết hợp ràng buộc `CHECK (available_seats >= 0)` trong `schema.sql`. Chọn cách này vì các luồng đặt cùng một suất được tuần tự hoá đúng số ghế còn lại (các suất khác nhau vẫn chạy song song), đồng thời tránh từ chối nhầm `409 NOT_ENOUGH_SEATS` khi lẫn request thanh toán lỗi. Đã kiểm chứng bằng các test đa luồng (`ExecutorService` + `CountDownLatch`) trong `BookingApiTest` và `BookingConcurrencyAndRollbackTest`.

### Cách bạn hoàn tác khi thanh toán lỗi

Đặt toàn bộ logic đặt vé trong `BookingService.createBooking` có `@Transactional`. Hệ thống trừ `available_seats` và `saveAndFlush` trước khi gọi `paymentGateway.charge(...)`; nếu cổng thanh toán ném `PaymentFailedException` (`RuntimeException`), Spring tự động rollback giao dịch nên số ghế giữ nguyên, không tạo vé `CONFIRMED`, và `GlobalExceptionHandler` trả về `402 PAYMENT_FAILED`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

- `SqlVerificationTest`: kiểm tra chạy thật 6 tệp SQL (`i1`–`i3`, `f1`–`f3`), ràng buộc bảng `refunds` (`f1_refunds_taoBangVaChanDuLieuSai`) và ràng buộc `CHECK (available_seats >= 0)` (`dbConstraint_availableSeatsKhongTheAm`).
- `MovieAndCustomerApiTest`: kiểm tra `GET /api/movies/{id}/showtimes` (5 trường DTO, mảng rỗng, 404) và toàn bộ API `/api/customers` (tạo khách, validate đầu số điện thoại/`memberLevel`, trùng email 409, JSON hỏng 400, phân trang & lọc `memberLevel`).
- `BookingApiTest` (HTTP thật qua `TestRestTemplate`):
  - `datVeHopLe_tinhGiamGiaGoldLamTronXuongVaTruGhe`: đặt vé hợp lệ, giảm giá 5% `GOLD` làm tròn xuống, hết ghế trả 409.
  - `datVeDuLieuSaiVaKhongTonTai`: validate `quantity`, JSON hỏng (400), khách/suất không tồn tại (404).
  - `thanhToanBiTuChoi_hoanTacGheVaKhongLuuVeConfirmed`: thanh toán > 1.000.000 trả 402 và hoàn tác toàn bộ dữ liệu.
  - `datVeDongThoiCungMotSuat_khongBanVuotVaKhongTuChoiNham` & `datVeDongThoiHaiSuatKhacNhau_duLieuKhopCaHai`: nhiều luồng đặt cùng 1 suất / 2 suất, không bán vượt, ghế khớp vé.
  - `datVeDongThoiLanThanhToanLoi_maTraVeVaDuLieuDung`: đặt đồng thời lẫn thanh toán lỗi, mã trả về và dữ liệu đều đúng.
  - `huyVe_traLaiGheVaChanHuyHaiLanKeCaDongThoi`: huỷ vé trả ghế đúng 1 lần, huỷ trùng trả `409 INVALID_STATE`, không tồn tại trả 404.
- `BookingConcurrencyAndRollbackTest`: bổ sung 8 test `MockMvc` kiểm tra lại đặt vé, hoàn tác 402, đồng thời và huỷ vé trên dữ liệu mẫu.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Rà soát các file SQL Pha 1 trên H2 chế độ MySQL | Chỉ ra `i3` sai tên bảng (`tickets`), `f1` gõ nhầm `BIGNIT ATUTO_INCREMENT` và thiếu `UNIQUE`/`CHECK`; gợi ý dùng `CAST(... AS DATE)` ở `f2` | **Giữ & sửa**: sửa lại `i3`, `f1`, `f2`, `f3`. Kiểm chứng bằng `SqlVerificationTest` chạy trực tiếp trên H2 (7/7 pass). |
| 2 | Cách chống oversell khi nhiều luồng đặt cùng lúc có lẫn thanh toán lỗi | Đưa ra 2 hướng: trừ ghế trước rồi bù trừ (2-TX) hoặc khoá bi quan `PESSIMISTIC_WRITE` trong 1 `@Transactional` | **Giữ `PESSIMISTIC_WRITE`, bỏ 2-TX**: vì 2-TX có thể trả nhầm 409 khi luồng khác giữ tạm ghế rồi lỗi thanh toán. Kiểm chứng bằng `BookingApiTest` (7/7 pass). |
| 3 | Cách validate `memberLevel` và tính giảm giá 5% khách `GOLD` | Dùng `String` + `@Pattern` cho `memberLevel` để trả đúng `400 VALIDATION_FAILED` có `details`; tính giảm giá bằng `(base * 95L) / 100L` | **Giữ**: tránh sai số `double` khi làm tròn xuống và đúng cấu trúc lỗi. Kiểm chứng bằng `MovieAndCustomerApiTest` và `BookingApiTest`. |
