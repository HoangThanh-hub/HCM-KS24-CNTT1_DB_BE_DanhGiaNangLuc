# Bài làm CinemaBox – Database + Backend

Họ tên: Trần Hoàng Thanh
Mã sinh viên: N24DTCN077
Lớp: CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [X] I1  - [X] I2  - [X] I3  - [X] Endpoint GET /api/bookings/{id}
- [X] F1  - [X] F2  - [X] F3  - [X] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Dùng `PESSIMISTIC_WRITE` để khóa dòng suất chiếu trong transaction đặt vé; các yêu cầu cùng suất phải kiểm tra số ghế lần lượt. Chỉ cập nhật số ghế sau khi cổng thanh toán thành công. Test `concurrentRequestsCannotSellMoreSeatsThanAvailable` gửi 10 yêu cầu cùng lúc khi còn 5 ghế: đúng 5 yêu cầu thành công, 5 yêu cầu nhận 409; test cũng kiểm tra số ghế còn lại cộng số vé đã xác nhận bằng số ghế ban đầu.

### Cách bạn hoàn tác khi thanh toán lỗi

Gọi cổng thanh toán trước khi thay đổi số ghế hoặc lưu booking. Khi `PaymentFailedException` được ném ra, exception thoát khỏi transaction và làm transaction rollback; API trả 402 `PAYMENT_FAILED`. Test `declinedPaymentLeavesSeatsAndBookingsUnchanged` xác nhận số ghế giữ nguyên và không phát sinh booking. Test đồng thời hỗn hợp cũng kiểm tra giao dịch bị từ chối không làm sai số ghế hay booking đã thanh toán.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `BookingApiTest`:

- `goldBookingAppliesFifteenPercentDiscountAndSavesPayment`: giảm 15% cho GOLD, làm tròn xuống, lưu booking và mã thanh toán.
- `invalidQuantityReturnsValidationErrorAndMissingRecordsReturnNotFound`: quantity sai trả validation error; customer/suất chiếu không tồn tại trả 404.
- `insufficientSeatsDoNotChargeOrChangeInventory`: thiếu ghế trả 409 và không đổi dữ liệu.
- `databaseRejectsNegativeAvailableSeats`: ràng buộc CSDL chặn cập nhật số ghế âm.
- `declinedPaymentLeavesSeatsAndBookingsUnchanged`: thanh toán bị từ chối thì số ghế không đổi, không tạo booking.
- `concurrentRequestsCannotSellMoreSeatsThanAvailable`: nhiều yêu cầu cùng suất không bán vượt số ghế.
- `concurrentRequestsAcrossTwoShowtimesKeepEachInventoryConsistent`: nhiều yêu cầu đồng thời trên hai suất không bán vượt ghế; kiểm tra tồn kho từng suất riêng.
- `concurrentSuccessfulAndDeclinedPaymentsKeepInventoryConsistent`: yêu cầu thành công đồng thời với yêu cầu bị từ chối vẫn giữ đúng số ghế, booking và payment reference.
- `cancellingConfirmedBookingRestoresSeatsAndCannotBeRepeated`: huỷ booking hoàn ghế, huỷ lần nữa trả `INVALID_STATE`.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | “Hãy đọc yêu cầu Pha 2 trong đề và các lớp Booking, Showtime, Customer, PaymentGateway hiện có. Tóm tắt các luồng đặt vé, mã lỗi, quy tắc giá và yêu cầu đồng thời; phân biệt phần bắt buộc với phần nâng cao trước khi sửa code.” | Lập checklist về POST booking, validation, 404/409/402, giảm giá GOLD, rollback thanh toán và xử lý cạnh tranh ghế. | Dùng checklist để định phạm vi; làm phần bắt buộc trước và chọn thêm huỷ vé cùng ràng buộc ghế không âm. |
| 2 | “Hãy triển khai POST /api/bookings theo cấu trúc controller-service-repository hiện tại. Tạo request/response DTO, quantity 1–8, trả đúng ApiError, tính GOLD giảm 15% làm tròn xuống, gọi PaymentGateway và không sửa FakePaymentGateway hay dependencies.” | Dùng Bean Validation, DTO riêng, transaction cho thao tác ghi; chuyển các lỗi nghiệp vụ sang mã HTTP đề bài. | Giữ cấu trúc DTO và validation; kiểm tra API bằng test cho GOLD, quantity sai và bản ghi không tồn tại. Không sửa gateway/dependencies. |
| 3 | “Hãy ngăn bán vượt ghế khi nhiều request đặt cùng một showtime. So sánh phương án lock phù hợp với JPA/H2 và đảm bảo payment bị từ chối không làm đổi số ghế hoặc tạo booking.” | Khóa pessimistic dòng showtime trong transaction; kiểm tra ghế dưới khóa, gọi payment, chỉ trừ ghế và lưu booking khi payment thành công. | Chọn `PESSIMISTIC_WRITE` vì cùng suất được xử lý tuần tự; xác minh bằng test 10 request/5 ghế và test hỗn hợp có giao dịch bị từ chối. |
| 4 | “Hãy viết JUnit 5 test cho các tình huống khó của API đặt vé: thanh toán bị từ chối, không đủ ghế, và nhiều request đồng thời trên một hoặc hai suất. Test phải kiểm tra cả HTTP status lẫn dữ liệu ghế/booking trong DB.” | Tạo fixture showtime riêng; kiểm tra payment fail không tạo booking, tổng ghế còn lại và vé CONFIRMED khớp số ghế ban đầu, mọi vé CONFIRMED có paymentRef. | Giữ các test trong `BookingApiTest`; chỉnh dữ liệu concurrency để kiểm tra riêng tồn kho từng suất và đảm bảo request bị payment từ chối vẫn còn đủ ghế tại thời điểm kiểm tra. `./gradlew test` chạy xanh. |
| 5 | “Hãy làm thêm phần nâng cao huỷ vé CONFIRMED và ràng buộc DB chặn available_seats âm. Không cho huỷ lặp làm cộng ghế hai lần; thêm test tương ứng.” | Khóa booking khi huỷ, xác thực trạng thái, khóa showtime và hoàn ghế trong cùng transaction; thêm CHECK constraint. | Giữ cách làm và test huỷ lặp/ràng buộc DB; xác minh huỷ lần hai trả `INVALID_STATE` và DB từ chối số ghế âm. |
