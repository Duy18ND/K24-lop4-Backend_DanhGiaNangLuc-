package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Sql(scripts = {"/schema.sql", "/data.sql"}, executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
@Sql(scripts = {"/schema.sql", "/data.sql"}, executionPhase = Sql.ExecutionPhase.AFTER_TEST_CLASS)
class BookingConcurrencyAndRollbackTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void datVeHopLe_tinhTienGoldGiam5PhanTramVaTruGhe() throws Exception {
        // Customer 1 là GOLD; Showtime 9 giá 80.000, còn 100 ghế
        String body = """
                { "customerId": 1, "showtimeId": 9, "quantity": 2 }
                """;
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(1))
                .andExpect(jsonPath("$.showtimeId").value(9))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(152000)) // 160000 * 95 / 100
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").isNotEmpty());

        Integer seatsAfter = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 9", Integer.class);
        assertEquals(98, seatsAfter);
    }

    @Test
    void datVeSaiDuLieuKhongTonTaiVaKhongDuGhe() throws Exception {
        // quantity ngoài 1..5 -> 400 VALIDATION_FAILED
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 9, "quantity": 6 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        // Khách không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 9999, "showtimeId": 9, "quantity": 1 }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Suất chiếu 10 còn 0 ghế -> 409 NOT_ENOUGH_SEATS
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 10, "quantity": 1 }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));
    }

    @Test
    void thanhToanBiTuChoi_tra402VaHoanTacDuLieu() throws Exception {
        // Showtime 14 có price = 250.000, available_seats = 40.
        // Customer 2 (STANDARD) đặt 5 vé -> totalAmount = 1.250.000 > 1.000.000 -> FakePaymentGateway từ chối.
        int seatsBefore = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 14", Integer.class);
        long bookingsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED'", Long.class);

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 14, "quantity": 5 }
                                """))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        int seatsAfter = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 14", Integer.class);
        long bookingsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED'", Long.class);

        assertEquals(seatsBefore, seatsAfter, "Số ghế phải được hoàn tác nguyên vẹn khi thanh toán lỗi");
        assertEquals(bookingsBefore, bookingsAfter, "Không được tồn tại vé CONFIRMED nào khi thanh toán lỗi");
    }

    @Test
    void nhieuLuongDatCungLucMotSuat_khongBanVuotVaKhongTuChoiNham() throws Exception {
        // Showtime 7 có available_seats = 8, price = 90.000. Cho 16 luồng cùng đặt mỗi luồng 1 vé.
        int initialSeats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 7", Integer.class);
        long initialConfirmedQty = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = 7 AND status = 'CONFIRMED'",
                Long.class);
        assertEquals(8, initialSeats);

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                MvcResult res = mvc.perform(post("/api/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        { "customerId": 2, "showtimeId": 7, "quantity": 1 }
                                        """))
                        .andReturn();
                return res.getResponse().getStatus();
            }));
        }

        ready.await();
        start.countDown();

        int createdCount = 0;
        int notEnoughCount = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 201) {
                createdCount++;
            } else if (code == 409) {
                notEnoughCount++;
            } else {
                throw new AssertionError("Mã trạng thái không mong đợi: " + code);
            }
        }
        pool.shutdown();

        assertEquals(8, createdCount, "Phải bán đúng 8 vé khi còn 8 ghế");
        assertEquals(8, notEnoughCount, "8 luồng còn lại phải nhận 409 NOT_ENOUGH_SEATS");

        int finalSeats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 7", Integer.class);
        long finalConfirmedQty = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = 7 AND status = 'CONFIRMED'",
                Long.class);
        long confirmedWithoutPaymentRef = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 7 AND status = 'CONFIRMED' AND (payment_ref IS NULL OR payment_ref = '')",
                Long.class);

        assertEquals(0, finalSeats);
        assertEquals(initialSeats, finalSeats + (finalConfirmedQty - initialConfirmedQty));
        assertEquals(0, confirmedWithoutPaymentRef);
    }

    @Test
    void datVeDongThoiLanThanhToanLoi_duLieuVaMaTraVeDeuDung() throws Exception {
        // Đặt số ghế showtime 14 (price = 250.000) thành 6 ghế để test đồng thời lẫn thanh toán lỗi.
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 6 WHERE id = 14");

        // 5 request hợp lệ (quantity = 2 -> 500.000 <= 1.000.000) + 4 request thanh toán lỗi (quantity = 5 -> 1.250.000 > 1.000.000)
        // Với 6 ghế: đúng 3 request hợp lệ (3 * 2 = 6 ghế) phải thành công (201),
        // 2 request hợp lệ còn lại nhận 409,
        // các request quantity=5 nhận 402 (nếu còn >= 5 ghế lúc đến lượt) hoặc 409 (nếu còn < 5 ghế).
        int totalRequests = 9;
        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < totalRequests; i++) {
            final int qty = (i < 4) ? 5 : 2; // 4 request lỗi thanh toán, 5 request hợp lệ
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                String payload = String.format("""
                        { "customerId": 2, "showtimeId": 14, "quantity": %d }
                        """, qty);
                MvcResult res = mvc.perform(post("/api/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn();
                return res.getResponse().getStatus();
            }));
        }

        ready.await();
        start.countDown();

        int ok201 = 0;
        int fail402 = 0;
        int conflict409 = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 201) {
                ok201++;
            } else if (code == 402) {
                fail402++;
            } else if (code == 409) {
                conflict409++;
            } else {
                throw new AssertionError("Không được trả mã lỗi khác 201/402/409, nhận được: " + code);
            }
        }
        pool.shutdown();

        assertEquals(3, ok201, "Cả 6 ghế phải được bán cho đúng 3 request hợp lệ (mỗi request 2 vé)");
        assertEquals(totalRequests, ok201 + fail402 + conflict409);

        int finalSeats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 14", Integer.class);
        long confirmedQty = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED'",
                Long.class);
        long missingPaymentRef = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED' AND payment_ref IS NULL",
                Long.class);

        assertEquals(0, finalSeats);
        assertEquals(6, confirmedQty);
        assertEquals(0, missingPaymentRef);
    }

    @Test
    void huyVe_traLaiGheVaChanHuyLai() throws Exception {
        // Booking 1 trong data.sql: customer_id=1, showtime_id=1, quantity=2, status=CONFIRMED; showtime 1 có 35 ghế
        mvc.perform(post("/api/bookings/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.quantity").value(2));

        Integer seatsAfter = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 1", Integer.class);
        assertEquals(37, seatsAfter);

        // Huỷ lại lần 2 -> 409 INVALID_STATE, không cộng ghế thêm
        mvc.perform(post("/api/bookings/1/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        Integer seatsAfterSecond = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 1", Integer.class);
        assertEquals(37, seatsAfterSecond);

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/bookings/9999/cancel"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void huyVeDongThoiHaiLuong_chiMotLuongThanhCongVaTraGheDungMotLan() throws Exception {
        // Booking 4 trong data.sql: showtime_id=1, quantity=4, status=CONFIRMED; showtime 1 đang có 35 ghế
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return mvc.perform(post("/api/bookings/4/cancel"))
                        .andReturn().getResponse().getStatus();
            }));
        }

        ready.await();
        start.countDown();

        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : futures) {
            codes.add(f.get());
        }
        pool.shutdown();

        assertTrue(codes.contains(200));
        assertTrue(codes.contains(409));

        Integer seatsAfter = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 1", Integer.class);
        assertEquals(39, seatsAfter);
    }

    @Test
    void nhieuLuongDatDongThoiVaoHaiSuatKhacNhau_khongSuatNaoBanVuot() throws Exception {
        // Showtime 7 còn 8 ghế, Showtime 13 còn 19 ghế -> giảm showtime 13 xuống 5 ghế cho test nhanh & chặt
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 5 WHERE id = 13");

        int threads = 20; // 10 vào showtime 7 (8 ghế), 10 vào showtime 13 (5 ghế)
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<int[]>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final long showtimeId = (i % 2 == 0) ? 7L : 13L;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                String payload = String.format("""
                        { "customerId": 2, "showtimeId": %d, "quantity": 1 }
                        """, showtimeId);
                int status = mvc.perform(post("/api/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn().getResponse().getStatus();
                return new int[] {(int) showtimeId, status};
            }));
        }

        ready.await();
        start.countDown();

        int ok7 = 0, ok13 = 0;
        for (Future<int[]> f : futures) {
            int[] res = f.get();
            assertNotNull(res);
            assertTrue(res[1] == 201 || res[1] == 409, "Mã lỗi bất thường: " + res[1]);
            if (res[0] == 7 && res[1] == 201) ok7++;
            if (res[0] == 13 && res[1] == 201) ok13++;
        }
        pool.shutdown();

        assertEquals(8, ok7);
        assertEquals(5, ok13);
        assertEquals(0, jdbcTemplate.queryForObject("SELECT available_seats FROM showtimes WHERE id = 7", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT available_seats FROM showtimes WHERE id = 13", Integer.class));
    }
}
