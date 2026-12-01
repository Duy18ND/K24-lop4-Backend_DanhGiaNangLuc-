package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.booking.CreateBookingRequest;
import vn.rikkei.cinemabox.common.ApiError;
import vn.rikkei.cinemabox.movie.Movie;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.Room;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BookingApiTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Showtime createTestShowtime(long price, int seats) {
        Movie movie = movieRepository.findById(1L).orElseThrow();
        Room room = roomRepository.findById(1L).orElseThrow();
        Showtime s = new Showtime();
        s.setMovie(movie);
        s.setRoom(room);
        s.setStartTime(LocalDateTime.of(2026, 12, 10, 19, 0));
        s.setPrice(price);
        s.setAvailableSeats(seats);
        return showtimeRepository.saveAndFlush(s);
    }

    @Test
    void datVeHopLe_tinhGiamGiaGoldLamTronXuongVaTruGhe() {
        // Giá lẻ 75001 * 1 * 95 / 100 = 71250 (làm tròn xuống từ 71250.95)
        Showtime showtime = createTestShowtime(75001L, 5);

        // Khách id=1 là GOLD
        ResponseEntity<BookingResponse> goldRes = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(1L, showtime.getId(), 1), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, goldRes.getStatusCode());
        assertNotNull(goldRes.getBody());
        assertEquals(71250L, goldRes.getBody().totalAmount());
        assertEquals("CONFIRMED", goldRes.getBody().status());
        assertNotNull(goldRes.getBody().paymentRef());

        // Khách id=2 là STANDARD, đặt đúng 4 ghế còn lại
        ResponseEntity<BookingResponse> stdRes = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 4), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, stdRes.getStatusCode());
        assertNotNull(stdRes.getBody());
        assertEquals(300004L, stdRes.getBody().totalAmount());

        int remaining = showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats();
        assertEquals(0, remaining);

        // Đặt thêm khi đã hết ghế -> 409 NOT_ENOUGH_SEATS
        ResponseEntity<ApiError> soldOut = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 1), ApiError.class);
        assertEquals(HttpStatus.CONFLICT, soldOut.getStatusCode());
        assertNotNull(soldOut.getBody());
        assertEquals("NOT_ENOUGH_SEATS", soldOut.getBody().error());
    }

    @Test
    void datVeDuLieuSaiVaKhongTonTai() {
        Showtime showtime = createTestShowtime(80000L, 10);

        // quantity = 6 (> 5) -> 400 VALIDATION_FAILED
        ResponseEntity<ApiError> badQty = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 6), ApiError.class);
        assertEquals(HttpStatus.BAD_REQUEST, badQty.getStatusCode());
        assertEquals("VALIDATION_FAILED", badQty.getBody().error());

        // customerId không tồn tại -> 404 NOT_FOUND
        ResponseEntity<ApiError> missingCustomer = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(99999L, showtime.getId(), 1), ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, missingCustomer.getStatusCode());
        assertEquals("NOT_FOUND", missingCustomer.getBody().error());

        // showtimeId không tồn tại -> 404 NOT_FOUND
        ResponseEntity<ApiError> missingShowtime = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, 99999L, 1), ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, missingShowtime.getStatusCode());
        assertEquals("NOT_FOUND", missingShowtime.getBody().error());

        // JSON hỏng -> 400 BAD_REQUEST
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<ApiError> badJson = restTemplate.postForEntity(
                "/api/bookings", new HttpEntity<>("{broken", headers), ApiError.class);
        assertEquals(HttpStatus.BAD_REQUEST, badJson.getStatusCode());
        assertEquals("BAD_REQUEST", badJson.getBody().error());

        // Dữ liệu ghế không hề thay đổi
        assertEquals(10, showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats());
    }

    @Test
    void thanhToanBiTuChoi_hoanTacGheVaKhongLuuVeConfirmed() {
        // 250000 * 5 = 1250000 > 1000000 => FakePaymentGateway từ chối
        Showtime showtime = createTestShowtime(250000L, 10);

        ResponseEntity<ApiError> res = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 5), ApiError.class);

        assertEquals(HttpStatus.PAYMENT_REQUIRED, res.getStatusCode());
        assertNotNull(res.getBody());
        assertEquals(402, res.getBody().status());
        assertEquals("PAYMENT_FAILED", res.getBody().error());

        // Kiểm tra CSDL: số ghế giữ nguyên 10, không có vé nào được tạo cho suất chiếu này
        int remaining = showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats();
        assertEquals(10, remaining);

        Integer bookingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ?", Integer.class, showtime.getId());
        assertEquals(0, bookingCount);
    }

    @Test
    void datVeDongThoiCungMotSuat_khongBanVuotVaKhongTuChoiNham() throws Exception {
        int initialSeats = 10;
        int totalRequests = 20;
        Showtime showtime = createTestShowtime(100000L, initialSeats);

        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < totalRequests; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                ResponseEntity<String> r = restTemplate.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 1), String.class);
                return r.getStatusCode().value();
            }));
        }

        ready.await();
        start.countDown();

        int created = 0;
        int conflict = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 201) {
                created++;
            } else if (code == 409) {
                conflict++;
            } else {
                fail("Mã HTTP không mong đợi: " + code);
            }
        }
        pool.shutdown();

        assertEquals(initialSeats, created);
        assertEquals(totalRequests - initialSeats, conflict);

        int remaining = showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats();
        assertEquals(0, remaining);

        Map<String, Object> agg = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS cnt, COALESCE(SUM(quantity), 0) AS qty, " +
                "SUM(CASE WHEN payment_ref IS NULL THEN 1 ELSE 0 END) AS null_refs " +
                "FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                showtime.getId());
        assertEquals(initialSeats, ((Number) agg.get("cnt")).intValue());
        assertEquals(initialSeats, ((Number) agg.get("qty")).intValue());
        assertEquals(0, ((Number) agg.get("null_refs")).intValue());
    }

    @Test
    void datVeDongThoiHaiSuatKhacNhau_duLieuKhopCaHai() throws Exception {
        Showtime st1 = createTestShowtime(90000L, 6);
        Showtime st2 = createTestShowtime(90000L, 8);

        int threadsPerShowtime = 12;
        int totalThreads = threadsPerShowtime * 2;
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> f1 = new ArrayList<>();
        List<Future<Integer>> f2 = new ArrayList<>();

        for (int i = 0; i < threadsPerShowtime; i++) {
            f1.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return restTemplate.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, st1.getId(), 1), String.class)
                        .getStatusCode().value();
            }));
            f2.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return restTemplate.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, st2.getId(), 1), String.class)
                        .getStatusCode().value();
            }));
        }

        ready.await();
        start.countDown();

        int ok1 = 0, ok2 = 0;
        for (Future<Integer> f : f1) if (f.get() == 201) ok1++;
        for (Future<Integer> f : f2) if (f.get() == 201) ok2++;
        pool.shutdown();

        assertEquals(6, ok1);
        assertEquals(8, ok2);
        assertEquals(0, showtimeRepository.findById(st1.getId()).orElseThrow().getAvailableSeats());
        assertEquals(0, showtimeRepository.findById(st2.getId()).orElseThrow().getAvailableSeats());
    }

    @Test
    void datVeDongThoiLanThanhToanLoi_maTraVeVaDuLieuDung() throws Exception {
        // Giá 300000, 8 ghế:
        // - 4 request hợp lệ: quantity=2 => 600000 <= 1M (tổng cần đúng 8 ghế)
        // - 4 request thanh toán lỗi: quantity=4 => 1200000 > 1M (từ chối 402 nếu >=4 ghế, 409 nếu <4 ghế)
        Showtime showtime = createTestShowtime(300000L, 8);

        int total = 8;
        ExecutorService pool = Executors.newFixedThreadPool(total);
        CountDownLatch ready = new CountDownLatch(total);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> validFutures = new ArrayList<>();
        List<Future<Integer>> failPaymentFutures = new ArrayList<>();

        for (int i = 0; i < 4; i++) {
            validFutures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return restTemplate.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 2), String.class)
                        .getStatusCode().value();
            }));
            failPaymentFutures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return restTemplate.postForEntity(
                        "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 4), String.class)
                        .getStatusCode().value();
            }));
        }

        ready.await();
        start.countDown();

        // Tất cả 4 request hợp lệ đều phải thành công 201, không bị từ chối nhầm do các request thanh toán lỗi!
        for (Future<Integer> f : validFutures) {
            assertEquals(201, f.get());
        }
        for (Future<Integer> f : failPaymentFutures) {
            int status = f.get();
            assertTrue(status == 402 || status == 409, "Request thanh toán lỗi chỉ được trả 402 hoặc 409, nhận: " + status);
        }
        pool.shutdown();

        int remaining = showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats();
        int soldQty = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtime.getId());
        assertEquals(0, remaining);
        assertEquals(8, soldQty);
        assertEquals(8, remaining + soldQty);
    }

    @Test
    void huyVe_traLaiGheVaChanHuyHaiLanKeCaDongThoi() throws Exception {
        Showtime showtime = createTestShowtime(100000L, 10);

        ResponseEntity<BookingResponse> created = restTemplate.postForEntity(
                "/api/bookings", new CreateBookingRequest(2L, showtime.getId(), 3), BookingResponse.class);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        Long bookingId = created.getBody().id();
        assertEquals(7, showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats());

        // Gửi 5 luồng huỷ cùng một vé đồng thời: chỉ đúng 1 luồng thành công 200, 4 luồng còn lại 409 INVALID_STATE
        int threads = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return restTemplate.postForEntity("/api/bookings/" + bookingId + "/cancel", null, String.class);
            });
        }
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
        for (Callable<ResponseEntity<String>> task : tasks) {
            futures.add(pool.submit(task));
        }
        ready.await();
        start.countDown();

        int ok = 0, invalidState = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get();
            if (r.getStatusCode() == HttpStatus.OK) {
                ok++;
                assertTrue(r.getBody().contains("\"status\":\"CANCELLED\""));
            } else if (r.getStatusCode() == HttpStatus.CONFLICT) {
                invalidState++;
                assertTrue(r.getBody().contains("\"error\":\"INVALID_STATE\""));
            } else {
                fail("Mã HTTP không mong đợi khi huỷ vé: " + r.getStatusCode());
            }
        }
        pool.shutdown();

        assertEquals(1, ok);
        assertEquals(threads - 1, invalidState);
        // Số ghế được hoàn lại đúng 1 lần về 10
        assertEquals(10, showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats());

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        ResponseEntity<ApiError> notFound = restTemplate.postForEntity(
                "/api/bookings/999999/cancel", null, ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
        assertEquals("NOT_FOUND", notFound.getBody().error());
    }
}
