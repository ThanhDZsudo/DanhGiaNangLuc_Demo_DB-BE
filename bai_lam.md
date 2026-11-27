# Bài làm CinemaBox – Database + Backend

Họ tên: Nguyễn Tiến Thành
Mã sinh viên: PTIT-HN-205
Lớp:K24-CNNT3

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/showtimes/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có): Đã kiểm tra và chạy thử toàn bộ câu truy vấn SQL và API trên H2 / `mvn test`.

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Chọn kết hợp khoá công bằng `ReentrantLock` theo từng `showtimeId` (`ConcurrentHashMap<Long, ReentrantLock>`) ở lớp `BookingService` bên ngoài `TransactionTemplate`, cùng khoá bi quan `LockModeType.PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) khi đọc `Showtime` và ràng buộc `CHECK (available_seats >= 0)` trong `schema.sql`.
Lý do: vì `FakePaymentGateway.charge` mất ~80 ms, nếu chỉ dùng DB lock cho mọi luồng chờ sẽ giữ kết nối Hikari và dễ chạm `LOCK_TIMEOUT=10000` của H2, còn nếu trừ ghế trước không khoá sẽ dễ từ chối nhầm luồng hợp lệ khi một giao dịch khác sắp thất bại thanh toán; khoá ngoài DB theo `showtimeId` giúp hai suất chiếu khác nhau vẫn chạy song song, transaction commit xong trước khi nhả khoá và các luồng chờ không chiếm kết nối DB.
Đã kiểm chứng bằng lớp test đa luồng `BookingConcurrencyTest` (20 luồng vào 1 suất, 10 luồng lẫn thanh toán lỗi > 1.000.000đ, và 20 luồng vào 2 suất khác nhau).

### Cách bạn hoàn tác khi thanh toán lỗi

Toàn bộ luồng đặt vé (kiểm tra khách hàng/suất chiếu, kiểm tra đủ ghế, trừ `available_seats`, gọi `paymentGateway.charge(...)`, lưu `Booking`) chạy trong một transaction qua `TransactionTemplate`. Khi `FakePaymentGateway.charge(...)` ném `PaymentFailedException` (runtime exception), `TransactionTemplate` tự động rollback toàn bộ thay đổi trong transaction nên `available_seats` của suất chiếu giữ nguyên và không có đơn `CONFIRMED` nào được lưu xuống DB, đồng thời `GlobalExceptionHandler` trả về HTTP `402` với mã lỗi `PAYMENT_FAILED`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

- Lớp `CinemaBoxApiTest`:
  - `showtimeGetById_validAndErrors`: kiểm tra `GET /api/showtimes/{id}` trả `200` đủ 6 trường, id không tồn tại trả `404 NOT_FOUND`, tham số sai kiểu trả `400 BAD_REQUEST`.
  - `customerCreateGetAndValidationAndConflict`: kiểm tra tạo khách hàng `201` (mặc định `STANDARD`), đọc lại bằng `GET /api/customers/{id}`, không tồn tại trả `404`, trùng email trả `409 CONFLICT`, dữ liệu sai trả `400 VALIDATION_FAILED` nêu đủ tên trường trong `details`, JSON hỏng trả `400 BAD_REQUEST`.
  - `customerListPaginationAndBadParams`: kiểm tra phân trang mặc định, trang cuối, trang vượt quá tổng số trang và các trường hợp `page`/`size` âm, vượt ngưỡng hoặc sai kiểu đều trả `400 BAD_REQUEST`.
  - `bookingCreate_standardAndGoldDiscountAndRounding`: kiểm tra đặt vé `201`, giảm 10% cho khách `GOLD` và làm tròn xuống tới đồng.
  - `bookingCreate_validationNotFoundAndNotEnoughSeats`: kiểm tra dữ liệu đặt vé sai (`400 VALIDATION_FAILED`), khách/suất chiếu không tồn tại (`404`), vượt số ghế (`409 NOT_ENOUGH_SEATS`) và đặt đúng bằng số ghế còn lại.
  - `bookingCreate_thanhToanBiTuChoi_duLieuDuocHoanTac`: kiểm tra giao dịch > 1.000.000đ bị từ chối trả `402 PAYMENT_FAILED`, `available_seats` giữ nguyên và không sinh thêm bản ghi `Booking`.
  - `bookingCancel_validInvalidStateAndNotFound`: kiểm tra `POST /api/bookings/{id}/cancel` chuyển `CANCELLED` và trả lại ghế, huỷ lại lần 2 trả `409 INVALID_STATE`, id không tồn tại trả `404`.
  - `sqlFilesAndDatabaseConstraints_allValid`: chạy kiểm chứng các file SQL (`i1`–`i3`, `f1`–`f3`), các ràng buộc của bảng `reviews` và ràng buộc DB `ck_showtimes_available_seats` chặn số ghế âm.
- Lớp `BookingConcurrencyTest`:
  - `nhieuLuongDatCungMotSuat_khongBanVuotKhongTuChoiNham`: 20 luồng đặt đồng thời vào suất chiếu còn 8 ghế -> đúng 8 `201`, 12 `409`, `available_seats = 0`.
  - `nhieuLuongDatLanThanhToanLoi_duLieuVaMaTraVeVanDung`: 10 luồng đồng thời gồm 5 luồng vượt hạn mức (> 1.000.000đ) và 5 luồng hợp lệ -> cả 5 luồng hợp lệ đều đặt được (`201`), tổng ghế khớp hoàn toàn.
  - `nhieuLuongDatHaiSuatKhacNhau_caHaiKhongBanVuot`: 20 luồng đặt đồng thời vào 2 suất chiếu khác nhau -> cả 2 suất đều không bán vượt và khớp tổng vé `CONFIRMED`.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Rà soát 6 câu truy vấn SQL trong `sql/intern` và `sql/fresher` | Chỉ ra lỗi sai tên bảng/cột so với `schema.sql`, thiếu `ORDER BY`, thiếu `LEFT JOIN` ở F2 và các ràng buộc bảng `reviews` ở F1 | Sửa lại toàn bộ 6 tệp SQL theo đúng `schema.sql` và chạy kiểm chứng từng câu qua test `JdbcTemplate` trên H2 |
| 2 | Cách xử lý đặt vé đồng thời khi `FakePaymentGateway` trễ 80ms và có lỗi thanh toán | Đề xuất dùng `ReentrantLock` theo `showtimeId` bọc `TransactionTemplate` + `PESSIMISTIC_WRITE`, kèm `CHECK (available_seats >= 0)` | Giữ giải pháp vì tránh cạn DB pool/timeout khi nhiều luồng chờ và không từ chối nhầm luồng hợp lệ; đã kiểm chứng bằng `BookingConcurrencyTest` |
| 3 | Lỗi test thất bại với ký tự tiếng Việt khi chạy `mvn test` trên Windows | Phát hiện `@Sql` đọc `data.sql` theo encoding mặc định Windows thay vì UTF-8 làm hỏng dữ liệu tiếng Việt cho các test sau | Thêm `config = @SqlConfig(encoding = "UTF-8")` cho `@Sql` trong `CinemaBoxApiTest` và `BookingConcurrencyTest`, chạy lại `mvn test` xanh cả 13/13 test |
