package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.booking.CreateBookingRequest;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Kiểm thử đồng thời (multi-thread) cho API đặt vé:
 * đảm bảo không bán vượt ghế, không từ chối nhầm, cân bằng ghế và xử lý đúng khi lẫn thanh toán lỗi.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Sql(
        scripts = {"/schema.sql", "/data.sql"},
        config = @SqlConfig(encoding = "UTF-8"),
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class BookingConcurrencyTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void nhieuLuongDatCungMotSuat_khongBanVuotKhongTuChoiNham() throws Exception {
        long showtimeId = 7L; // có 8 ghế trống, giá 90.000
        int initialSeats = showtimeRepository.findById(showtimeId).orElseThrow().getAvailableSeats();
        int initialConfirmedQty = sumConfirmedSeats(showtimeId);

        int threads = 20;
        List<ResponseEntity<String>> responses = runConcurrently(threads, i ->
                restTemplate.postForEntity("/api/bookings",
                        new CreateBookingRequest(2L, showtimeId, 1), String.class));

        long created = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count();
        long notEnough = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT).count();

        assertEquals(initialSeats, created);
        assertEquals(threads - initialSeats, notEnough);

        Showtime after = showtimeRepository.findById(showtimeId).orElseThrow();
        assertEquals(0, after.getAvailableSeats());
        int newConfirmedQty = sumConfirmedSeats(showtimeId) - initialConfirmedQty;
        assertEquals(initialSeats, after.getAvailableSeats() + newConfirmedQty);
        assertAllConfirmedHavePaymentRef();
    }

    @Test
    void nhieuLuongDatLanThanhToanLoi_duLieuVaMaTraVeVanDung() throws Exception {
        // Suất chiếu 1 có 35 ghế, giá 120.000. Điều chỉnh về đúng 10 ghế để test biên lẫn thanh toán lỗi.
        long showtimeId = 1L;
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 10 WHERE id = ?", showtimeId);
        int initialConfirmedQty = sumConfirmedSeats(showtimeId);

        // 5 luồng đặt 10 vé (1.200.000 > 1.000.000 -> phải bị 402 hoặc 409 nếu không còn đủ 10 ghế)
        // 5 luồng đặt 2 vé (240.000 -> tổng 10 vé hợp lệ, cả 5 phải đặt thành công!)
        int totalThreads = 10;
        List<ResponseEntity<String>> responses = runConcurrently(totalThreads, idx -> {
            int qty = (idx < 5) ? 10 : 2;
            return restTemplate.postForEntity("/api/bookings",
                    new CreateBookingRequest(2L, showtimeId, qty), String.class);
        });

        long createdCount = 0;
        long paymentFailedCount = 0;
        long notEnoughCount = 0;

        for (int i = 0; i < totalThreads; i++) {
            ResponseEntity<String> res = responses.get(i);
            if (i < 5) {
                assertTrue(
                        res.getStatusCode() == HttpStatus.PAYMENT_REQUIRED || res.getStatusCode() == HttpStatus.CONFLICT,
                        "Luồng vượt hạn mức phải trả 402 hoặc 409, nhận: " + res.getStatusCode());
                if (res.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) {
                    paymentFailedCount++;
                } else {
                    notEnoughCount++;
                }
            } else {
                assertEquals(HttpStatus.CREATED, res.getStatusCode(),
                        "Luồng hợp lệ phải đặt được, nhận: " + res.getStatusCode() + " - " + res.getBody());
                createdCount++;
            }
        }

        assertEquals(5, createdCount);
        assertEquals(5, paymentFailedCount + notEnoughCount);
        assertEquals(0, showtimeRepository.findById(showtimeId).orElseThrow().getAvailableSeats());
        assertEquals(10, sumConfirmedSeats(showtimeId) - initialConfirmedQty);
        assertAllConfirmedHavePaymentRef();
    }

    @Test
    void nhieuLuongDatHaiSuatKhacNhau_caHaiKhongBanVuot() throws Exception {
        // Suất 3: 42 ghế, giá 75.000 -> 10 luồng x 5 vé (8 thành công = 40 vé, 2 còn lại, 2 luồng 409)
        // Suất 6: 20 ghế, giá 110.000 -> 10 luồng x 3 vé (6 thành công = 18 vé, 2 còn lại, 4 luồng 409)
        int init3 = showtimeRepository.findById(3L).orElseThrow().getAvailableSeats();
        int init6 = showtimeRepository.findById(6L).orElseThrow().getAvailableSeats();
        int conf3 = sumConfirmedSeats(3L);
        int conf6 = sumConfirmedSeats(6L);

        List<ResponseEntity<BookingResponse>> responses = runConcurrently(20, idx -> {
            if (idx % 2 == 0) {
                return restTemplate.postForEntity("/api/bookings",
                        new CreateBookingRequest(2L, 3L, 5), BookingResponse.class);
            }
            return restTemplate.postForEntity("/api/bookings",
                    new CreateBookingRequest(2L, 6L, 3), BookingResponse.class);
        });

        long ok3 = 0;
        long ok6 = 0;
        for (int i = 0; i < 20; i++) {
            ResponseEntity<BookingResponse> res = responses.get(i);
            if (res.getStatusCode() == HttpStatus.CREATED) {
                if (i % 2 == 0) {
                    ok3++;
                } else {
                    ok6++;
                }
            } else {
                assertEquals(HttpStatus.CONFLICT, res.getStatusCode());
            }
        }

        assertEquals(8, ok3);
        assertEquals(6, ok6);
        assertEquals(2, showtimeRepository.findById(3L).orElseThrow().getAvailableSeats());
        assertEquals(2, showtimeRepository.findById(6L).orElseThrow().getAvailableSeats());
        assertEquals(init3, 2 + (sumConfirmedSeats(3L) - conf3));
        assertEquals(init6, 2 + (sumConfirmedSeats(6L) - conf6));
        assertAllConfirmedHavePaymentRef();
    }

    private <T> List<T> runConcurrently(int count, IntTask<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < count; i++) {
                final int index = i;
                Callable<T> callable = () -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return task.run(index);
                };
                futures.add(pool.submit(callable));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            List<T> results = new ArrayList<>(count);
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private int sumConfirmedSeats(long showtimeId) {
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtimeId);
        return total == null ? 0 : total;
    }

    private void assertAllConfirmedHavePaymentRef() {
        bookingRepository.findAll().stream()
                .filter(b -> "CONFIRMED".equals(b.getStatus()))
                .forEach(b -> assertNotNull(b.getPaymentRef()));
    }

    @FunctionalInterface
    private interface IntTask<T> {
        T run(int index) throws Exception;
    }
}
