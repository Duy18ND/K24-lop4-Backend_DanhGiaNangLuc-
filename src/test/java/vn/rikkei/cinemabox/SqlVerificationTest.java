package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class SqlVerificationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String readSql(String relativePath) throws Exception {
        return Files.readString(Path.of(relativePath), StandardCharsets.UTF_8);
    }

    private List<String> getColumnLabels(String sql) {
        return jdbcTemplate.query(sql, rs -> {
            ResultSetMetaData meta = rs.getMetaData();
            List<String> labels = new ArrayList<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                labels.add(meta.getColumnLabel(i).toLowerCase());
            }
            return labels;
        });
    }

    @Test
    void i1_phimTuoiLon_dungCotVaThuTu() throws Exception {
        String sql = readSql("sql/intern/i1_phim_tuoi_lon.sql");
        assertEquals(List.of("title", "age_rating", "duration_min"), getColumnLabels(sql));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        assertEquals(3, rows.size());
        assertEquals("T18", rows.get(0).get("age_rating"));
        assertEquals("Ngôi Nhà Trong Sương", rows.get(0).get("title"));
        assertEquals("T16", rows.get(1).get("age_rating"));
        assertEquals("Hành Tinh Cát Đỏ", rows.get(1).get("title"));
        assertEquals("T16", rows.get(2).get("age_rating"));
        assertEquals("Mật Mã Biển Đông", rows.get(2).get("title"));
    }

    @Test
    void i2_suatPhimHanhDong_dungCotVaKetQua() throws Exception {
        String sql = readSql("sql/intern/i2_suat_phim_hanh_dong.sql");
        assertEquals(List.of("title", "room_name", "start_time"), getColumnLabels(sql));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        assertEquals(7, rows.size());
        assertEquals("Mật Mã Biển Đông", rows.get(0).get("title"));
        assertEquals("Phòng 2", rows.get(0).get("room_name"));
    }

    @Test
    void i3_veNgay05_12_dung4BangVaThuTu() throws Exception {
        String sql = readSql("sql/intern/i3_ve_ngay_05_12.sql");
        assertEquals(List.of("booking_id", "full_name", "title", "start_time", "quantity"), getColumnLabels(sql));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        // Showtimes on 05/12: ids 3, 4, 5, 6, 7, 11, 12, 13
        // CONFIRMED bookings on those showtimes: ids 2(st3), 5(st5), 6(st4), 7(st11), 9(st6), 12(st3), 13(st12), 14(st7) => 8 rows
        assertEquals(8, rows.size());
        assertEquals(13L, ((Number) rows.get(0).get("booking_id")).longValue()); // 00:00:00
        assertEquals(2L, ((Number) rows.get(1).get("booking_id")).longValue());  // 09:30:00, id 2 before id 12
        assertEquals(12L, ((Number) rows.get(2).get("booking_id")).longValue()); // 09:30:00
    }

    @Test
    void f1_refunds_taoBangVaChanDuLieuSai() throws Exception {
        jdbcTemplate.execute("DROP TABLE IF EXISTS refunds");
        try {
            String ddl = readSql("sql/fresher/f1_refunds.sql");
            jdbcTemplate.execute(ddl);

            // Chèn hợp lệ với default status và created_at
            jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (1, 100000, 'Khách bận đột xuất')");
            Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM refunds WHERE booking_id = 1");
            assertNotNull(row.get("id"));
            assertEquals("PENDING", row.get("status"));
            assertNotNull(row.get("created_at"));

            // Chặn trùng booking_id (UNIQUE)
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (1, 50000, 'Trùng vé')"));

            // Chặn booking_id không tồn tại (FK)
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (99999, 50000, 'Vé ảo')"));

            // Chặn amount <= 0
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (2, 0, 'Số tiền 0')"));
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (2, -100, 'Số tiền âm')"));

            // Chặn status không hợp lệ
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason, status) VALUES (2, 50000, 'Lý do', 'DONE')"));

            // Chặn NULL ở cột bắt buộc
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (2, 50000, NULL)"));

            // Chặn reason quá 200 ký tự
            String tooLong = "a".repeat(201);
            assertThrows(DataAccessException.class, () ->
                    jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason) VALUES (2, 50000, ?)", tooLong));

            // Chấp nhận APPROVED và REJECTED
            jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason, status) VALUES (2, 67500, 'Hợp lệ', 'APPROVED')");
            jdbcTemplate.update("INSERT INTO refunds (booking_id, amount, reason, status) VALUES (4, 100000, 'Từ chối', 'REJECTED')");
        } finally {
            jdbcTemplate.execute("DROP TABLE IF EXISTS refunds");
        }
    }

    @Test
    void f2_doanhThuTheoNgay_dungKieuDateVaSoLieu() throws Exception {
        String sql = readSql("sql/fresher/f2_doanh_thu_theo_ngay.sql");
        assertEquals(List.of("ngay", "so_luot_dat", "doanh_thu"), getColumnLabels(sql));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        assertEquals(3, rows.size());
        assertInstanceOf(Date.class, rows.get(0).get("ngay"));
        assertEquals("2026-12-04", rows.get(0).get("ngay").toString());
        assertEquals(4L, ((Number) rows.get(0).get("so_luot_dat")).longValue());
        assertEquals(1331000L, ((Number) rows.get(0).get("doanh_thu")).longValue());

        assertEquals("2026-12-05", rows.get(1).get("ngay").toString());
        assertEquals(8L, ((Number) rows.get(1).get("so_luot_dat")).longValue());
        assertEquals(1709500L, ((Number) rows.get(1).get("doanh_thu")).longValue());

        assertEquals("2026-12-06", rows.get(2).get("ngay").toString());
        assertEquals(1L, ((Number) rows.get(2).get("so_luot_dat")).longValue());
        assertEquals(170000L, ((Number) rows.get(2).get("doanh_thu")).longValue());
    }

    @Test
    void f3_phongNhieuSuat_dungHavingVaThuTu() throws Exception {
        String sql = readSql("sql/fresher/f3_phong_nhieu_suat.sql");
        assertEquals(List.of("room_name", "so_suat", "tong_ghe_trong"), getColumnLabels(sql));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        assertEquals(4, rows.size());
        assertEquals("Phòng 1", rows.get(0).get("room_name"));
        assertEquals(4L, ((Number) rows.get(0).get("so_suat")).longValue());
        assertEquals("Phòng IMAX", rows.get(1).get("room_name"));
        assertEquals(4L, ((Number) rows.get(1).get("so_suat")).longValue());
        assertEquals("Phòng 2", rows.get(2).get("room_name"));
        assertEquals(3L, ((Number) rows.get(2).get("so_suat")).longValue());
        assertEquals("Phòng 3", rows.get(3).get("room_name"));
        assertEquals(3L, ((Number) rows.get(3).get("so_suat")).longValue());
    }

    @Test
    void dbConstraint_availableSeatsKhongTheAm() {
        assertThrows(DataAccessException.class, () ->
                jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = 1"));
    }
}
