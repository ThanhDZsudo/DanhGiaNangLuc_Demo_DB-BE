package vn.rikkei.cinemabox;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.test.web.servlet.MockMvc;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Kiểm thử tự động cho toàn bộ API (showtimes, customers, bookings, cancel),
 * ràng buộc DB, hoàn tác khi thanh toán lỗi và các câu lệnh SQL.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Sql(
        scripts = {"/schema.sql", "/data.sql"},
        config = @SqlConfig(encoding = "UTF-8"),
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class CinemaBoxApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void showtimeGetById_validAndErrors() throws Exception {
        mvc.perform(get("/api/showtimes/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.movieTitle").value("Biệt Đội Sấm Sét"))
                .andExpect(jsonPath("$.roomName").value("Phòng IMAX"))
                .andExpect(jsonPath("$.startTime").value("2026-12-04T19:00:00"))
                .andExpect(jsonPath("$.price").value(120000))
                .andExpect(jsonPath("$.availableSeats").value(35));

        mvc.perform(get("/api/showtimes/9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        mvc.perform(get("/api/showtimes/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void customerCreateGetAndValidationAndConflict() throws Exception {
        mvc.perform(post("/api/customers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fullName": "Trần Thị Thu",
                                  "email": "thu.tran@example.com",
                                  "phone": "0912345678"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(9))
                .andExpect(jsonPath("$.fullName").value("Trần Thị Thu"))
                .andExpect(jsonPath("$.email").value("thu.tran@example.com"))
                .andExpect(jsonPath("$.phone").value("0912345678"))
                .andExpect(jsonPath("$.memberLevel").value("STANDARD"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        mvc.perform(get("/api/customers/9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("thu.tran@example.com"));

        mvc.perform(get("/api/customers/9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Trùng email -> 409 CONFLICT
        mvc.perform(post("/api/customers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fullName": "Người Trùng",
                                  "email": "an.nguyen@example.com"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        // Sai validate tất cả các trường -> 400 VALIDATION_FAILED kèm details
        mvc.perform(post("/api/customers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fullName": "   ",
                                  "email": "not-an-email",
                                  "phone": "12345",
                                  "memberLevel": "VIP"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details", hasSize(4)))
                .andExpect(jsonPath("$.details[*].field",
                        containsInAnyOrder("fullName", "email", "phone", "memberLevel")));

        // JSON hỏng -> 400 BAD_REQUEST, không được trả 500
        mvc.perform(post("/api/customers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{ invalid json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void customerListPaginationAndBadParams() throws Exception {
        mvc.perform(get("/api/customers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalElements").value(8))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.content", hasSize(8)))
                .andExpect(jsonPath("$.content[0].id").value(1))
                .andExpect(jsonPath("$.content[7].id").value(8));

        mvc.perform(get("/api/customers?page=1&size=5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(5))
                .andExpect(jsonPath("$.totalElements").value(8))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.content", hasSize(3)))
                .andExpect(jsonPath("$.content[0].id").value(6));

        mvc.perform(get("/api/customers?page=5&size=5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.totalElements").value(8));

        mvc.perform(get("/api/customers?page=-1&size=10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        mvc.perform(get("/api/customers?page=0&size=51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        mvc.perform(get("/api/customers?page=0&size=0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        mvc.perform(get("/api/customers?page=abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void bookingCreate_standardAndGoldDiscountAndRounding() throws Exception {
        // Khách STANDARD (id=2), suất chiếu 9 (price=80000, seats=100), đặt 2 vé
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 9, "quantity": 2 }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(16))
                .andExpect(jsonPath("$.customerId").value(2))
                .andExpect(jsonPath("$.showtimeId").value(9))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(160000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef", startsWith("PAY-")))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        assertEquals(98, showtimeRepository.findById(9L).orElseThrow().getAvailableSeats());

        // Khách GOLD (id=1) được giảm 10% làm tròn xuống tới đồng: giá 1005 * 1 * 0.9 = 904.5 -> 904
        Showtime oddPriceShowtime = showtimeRepository.findById(9L).orElseThrow();
        oddPriceShowtime.setPrice(1005L);
        showtimeRepository.save(oddPriceShowtime);

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 1, "showtimeId": 9, "quantity": 1 }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(904));
    }

    @Test
    void bookingCreate_validationNotFoundAndNotEnoughSeats() throws Exception {
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": null, "showtimeId": 9, "quantity": 11 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details", hasSize(2)));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 9999, "showtimeId": 9, "quantity": 1 }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 9999, "quantity": 1 }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Suất chiếu 7 còn đúng 8 ghế: đặt 9 ghế -> 409 NOT_ENOUGH_SEATS, không đổi ghế
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 7, "quantity": 9 }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));
        assertEquals(8, showtimeRepository.findById(7L).orElseThrow().getAvailableSeats());

        // Đặt đúng bằng 8 ghế còn lại -> 201
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 7, "quantity": 8 }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.quantity").value(8));
        assertEquals(0, showtimeRepository.findById(7L).orElseThrow().getAvailableSeats());
    }

    @Test
    void bookingCreate_thanhToanBiTuChoi_duLieuDuocHoanTac() throws Exception {
        long initialBookingCount = bookingRepository.count();
        int initialSeats = showtimeRepository.findById(1L).orElseThrow().getAvailableSeats();

        // Khách STANDARD (id=2), suất chiếu 1 (price=120000), đặt 9 vé = 1.080.000 > 1.000.000 -> từ chối
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 1, "quantity": 9 }
                                """))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        assertEquals(initialSeats, showtimeRepository.findById(1L).orElseThrow().getAvailableSeats());
        assertEquals(initialBookingCount, bookingRepository.count());
    }

    @Test
    void bookingCancel_validInvalidStateAndNotFound() throws Exception {
        int beforeSeats = showtimeRepository.findById(1L).orElseThrow().getAvailableSeats();

        // Đơn 1 đang CONFIRMED (showtime 1, quantity 2)
        mvc.perform(post("/api/bookings/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertEquals(beforeSeats + 2, showtimeRepository.findById(1L).orElseThrow().getAvailableSeats());
        Booking updated = bookingRepository.findById(1L).orElseThrow();
        assertEquals("CANCELLED", updated.getStatus());

        // Huỷ lại đơn đã CANCELLED -> 409 INVALID_STATE
        mvc.perform(post("/api/bookings/1/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
        assertEquals(beforeSeats + 2, showtimeRepository.findById(1L).orElseThrow().getAvailableSeats());

        mvc.perform(post("/api/bookings/9999/cancel"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void sqlFilesAndDatabaseConstraints_allValid() throws Exception {
        List<Map<String, Object>> i1 = jdbcTemplate.queryForList(readSql("sql/intern/i1_phim_hanh_dong.sql"));
        assertEquals(4, i1.size());
        assertEquals(List.of("TITLE", "RELEASE_DATE"), i1.get(0).keySet().stream().map(String::toUpperCase).toList());
        assertEquals("Cuộc Đua Cuối Cùng", i1.get(0).get("TITLE"));

        List<Map<String, Object>> i2 = jdbcTemplate.queryForList(readSql("sql/intern/i2_suat_chieu_05_12.sql"));
        assertEquals(6, i2.size());
        assertEquals("Phòng 3", i2.get(0).get("ROOM_NAME"));
        assertEquals("Phòng 2", i2.get(2).get("ROOM_NAME")); // cùng 14:00 với Phòng IMAX, Phòng 2 xếp trước

        List<Map<String, Object>> i3 = jdbcTemplate.queryForList(readSql("sql/intern/i3_ve_cua_khach.sql"));
        assertEquals(3, i3.size());
        assertEquals(1L, ((Number) i3.get(0).get("BOOKING_ID")).longValue());

        List<Map<String, Object>> f2 = jdbcTemplate.queryForList(readSql("sql/fresher/f2_doanh_thu_theo_phim.sql"));
        assertEquals(10, f2.size());
        assertEquals(0L, ((Number) f2.get(9).get("SO_VE")).longValue());
        assertEquals(0L, ((Number) f2.get(9).get("DOANH_THU")).longValue());

        List<Map<String, Object>> f3 = jdbcTemplate.queryForList(readSql("sql/fresher/f3_khach_chi_tieu_cao.sql"));
        assertEquals(4, f3.size());
        assertEquals("binh.tran@example.com", f3.get(0).get("EMAIL"));
        assertEquals(3L, ((Number) f3.get(0).get("SO_LAN_DAT")).longValue());

        // Kiểm tra F1 (reviews) và các ràng buộc DB
        jdbcTemplate.execute("DROP TABLE IF EXISTS reviews");
        try {
            jdbcTemplate.execute(readSql("sql/fresher/f1_reviews.sql"));
            jdbcTemplate.update("INSERT INTO reviews (customer_id, movie_id, rating, content) VALUES (1, 1, 5, 'Hay')");
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbcTemplate.update("INSERT INTO reviews (customer_id, movie_id, rating) VALUES (1, 1, 4)"));
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbcTemplate.update("INSERT INTO reviews (customer_id, movie_id, rating) VALUES (1, 2, 6)"));
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbcTemplate.update("INSERT INTO reviews (customer_id, movie_id, rating) VALUES (999, 2, 4)"));
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbcTemplate.update("INSERT INTO reviews (customer_id, movie_id, rating, content) VALUES (1, 2, 4, ?)",
                            "a".repeat(501)));
        } finally {
            jdbcTemplate.execute("DROP TABLE IF EXISTS reviews");
        }

        // Kiểm tra ràng buộc DB chặn available_seats âm (Mục 4.3.4b)
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = 1"));
        assertTrue(showtimeRepository.findById(1L).orElseThrow().getAvailableSeats() >= 0);
    }

    private String readSql(String relativePath) throws Exception {
        String raw = Files.readString(Path.of(relativePath)).trim();
        assertTrue(raw.endsWith(";"), "Tệp SQL phải kết thúc bằng dấu ; : " + relativePath);
        return raw.substring(0, raw.length() - 1);
    }
}
