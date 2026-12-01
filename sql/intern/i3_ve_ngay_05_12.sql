-- I3. Vé đã xác nhận của các suất ngày 05/12/2026 (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT v.booking_id, v.full_name, m.title, s.start_time, v.quantity
FROM tickets v
JOIN showtimes s ON v.showtime_id = s.id
JOIN movies m ON s.movie_id = m.id
WHERE v.status = 'CONFIRMED'
  AND s.start_time >= '2026-12-05 00:00:00'
  AND s.start_time < '2026-12-06 00:00:00'
ORDER BY s.start_time ASC, v.booking_id ASC;