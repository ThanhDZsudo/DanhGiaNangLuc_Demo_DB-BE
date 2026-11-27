package vn.rikkei.cinemabox.booking;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** DTO đầu vào khi đặt vé. */
public record CreateBookingRequest(
        @NotNull(message = "Mã khách hàng không được để trống")
        Long customerId,

        @NotNull(message = "Mã suất chiếu không được để trống")
        Long showtimeId,

        @NotNull(message = "Số lượng vé không được để trống")
        @Min(value = 1, message = "Số lượng vé tối thiểu là 1")
        @Max(value = 10, message = "Số lượng vé tối đa là 10")
        Integer quantity) {
}
