package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private MovieRepository movieRepository;

    private Long testShowtimeId;
    private final List<Long> additionalTestShowtimeIds = new ArrayList<>();

    @BeforeEach
    void createTestShowtime() {
        additionalTestShowtimeIds.clear();
        testShowtimeId = createShowtime(12, 100_001L);
    }

    @AfterEach
    void removeTestShowtime() {
        if (testShowtimeId != null) {
            jdbcTemplate.update("DELETE FROM bookings WHERE showtime_id = ?", testShowtimeId);
            jdbcTemplate.update("DELETE FROM showtimes WHERE id = ?", testShowtimeId);
        }
        for (Long showtimeId : additionalTestShowtimeIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE showtime_id = ?", showtimeId);
            jdbcTemplate.update("DELETE FROM showtimes WHERE id = ?", showtimeId);
        }
    }

    @Test
    void goldBookingAppliesFifteenPercentDiscountAndSavesPayment() throws Exception {
        MvcResult result = createBooking(1L, testShowtimeId, 1)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(1))
                .andExpect(jsonPath("$.showtimeId").value(testShowtimeId))
                .andExpect(jsonPath("$.quantity").value(1))
                .andExpect(jsonPath("$.totalAmount").value(85_000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").value(org.hamcrest.Matchers.startsWith("PAY-")))
                .andReturn();

        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(showtimeRepository.findById(testShowtimeId).orElseThrow().getAvailableSeats()).isEqualTo(11);
        var saved = bookingRepository.findById(response.get("id").asLong()).orElseThrow();
        assertThat(saved.getPaymentRef()).startsWith("PAY-");
        assertThat(saved.getStatus()).isEqualTo("CONFIRMED");
    }

    @Test
    void invalidQuantityReturnsValidationErrorAndMissingRecordsReturnNotFound() throws Exception {
        createBooking(2L, testShowtimeId, 0)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("quantity"));

        createBooking(999_999L, testShowtimeId, 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        createBooking(2L, 999_999L, 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void insufficientSeatsDoNotChargeOrChangeInventory() throws Exception {
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 1 WHERE id = ?", testShowtimeId);

        createBooking(2L, testShowtimeId, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));

        assertThat(showtimeRepository.findById(testShowtimeId).orElseThrow().getAvailableSeats()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ?", Integer.class, testShowtimeId)).isZero();
    }

    @Test
    void databaseRejectsNegativeAvailableSeats() {
        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = ?", testShowtimeId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(showtimeRepository.findById(testShowtimeId).orElseThrow().getAvailableSeats()).isEqualTo(12);
    }

    @Test
    void declinedPaymentLeavesSeatsAndBookingsUnchanged() throws Exception {
        jdbcTemplate.update("UPDATE showtimes SET price = 250000, available_seats = 8 WHERE id = ?", testShowtimeId);

        createBooking(2L, testShowtimeId, 5)
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        assertThat(showtimeRepository.findById(testShowtimeId).orElseThrow().getAvailableSeats()).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ?", Integer.class, testShowtimeId)).isZero();
    }

    @Test
    void concurrentRequestsCannotSellMoreSeatsThanAvailable() throws Exception {
        jdbcTemplate.update("UPDATE showtimes SET price = 10000, available_seats = 5 WHERE id = ?", testShowtimeId);

        List<Integer> statuses = runTogether(10, ignored -> createBooking(2L, testShowtimeId, 1).andReturn()
                .getResponse().getStatus());

        assertThat(statuses.stream().filter(code -> code == 201)).hasSize(5);
        assertThat(statuses.stream().filter(code -> code == 409)).hasSize(5);
        assertInventoryReconciles(5);
    }

    @Test
    void concurrentSuccessfulAndDeclinedPaymentsKeepInventoryConsistent() throws Exception {
        jdbcTemplate.update("UPDATE showtimes SET price = 250000, available_seats = 15 WHERE id = ?", testShowtimeId);

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(11);
        ExecutorService executor = Executors.newFixedThreadPool(11);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                return createBooking(2L, testShowtimeId, 5).andReturn().getResponse().getStatus();
            }));
            for (int i = 0; i < 10; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return createBooking(2L, testShowtimeId, 1).andReturn().getResponse().getStatus();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(20, TimeUnit.SECONDS));
            }
            assertThat(statuses.stream().filter(code -> code == 201)).hasSize(10);
            assertThat(statuses.stream().filter(code -> code == 402)).hasSize(1);
            assertInventoryReconciles(15);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentRequestsAcrossTwoShowtimesKeepEachInventoryConsistent() throws Exception {
        Long secondShowtimeId = createShowtime(3, 10_000L);
        additionalTestShowtimeIds.add(secondShowtimeId);
        jdbcTemplate.update("UPDATE showtimes SET price = 10000, available_seats = 3 WHERE id = ?", testShowtimeId);

        List<Integer> statuses = runTogether(12, index -> {
            Long showtimeId = index % 2 == 0 ? testShowtimeId : secondShowtimeId;
            return createBooking(2L, showtimeId, 1).andReturn().getResponse().getStatus();
        });

        assertThat(statuses.stream().filter(code -> code == 201)).hasSize(6);
        assertThat(statuses.stream().filter(code -> code == 409)).hasSize(6);
        assertInventoryReconciles(testShowtimeId, 3);
        assertInventoryReconciles(secondShowtimeId, 3);
    }

    @Test
    void cancellingConfirmedBookingRestoresSeatsAndCannotBeRepeated() throws Exception {
        MvcResult createResult = createBooking(2L, testShowtimeId, 2)
                .andExpect(status().isCreated())
                .andReturn();
        long bookingId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("id").asLong();

        mvc.perform(post("/api/bookings/{id}/cancel", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertThat(showtimeRepository.findById(testShowtimeId).orElseThrow().getAvailableSeats()).isEqualTo(12);
        mvc.perform(post("/api/bookings/{id}/cancel", bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }

    private Long createShowtime(int seats, long price) {
        Showtime showtime = new Showtime();
        showtime.setMovie(movieRepository.getReferenceById(1L));
        showtime.setRoom(roomRepository.getReferenceById(1L));
        showtime.setStartTime(java.time.LocalDateTime.now().plusDays(1));
        showtime.setPrice(price);
        showtime.setAvailableSeats(seats);
        return showtimeRepository.saveAndFlush(showtime).getId();
    }

    private org.springframework.test.web.servlet.ResultActions createBooking(
            Long customerId, Long showtimeId, int quantity) throws Exception {
        String request = """
                {"customerId":%d,"showtimeId":%d,"quantity":%d}
                """.formatted(customerId, showtimeId, quantity);
        return mvc.perform(post("/api/bookings")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request));
    }

    private List<Integer> runTogether(int count, CheckedIntSupplier action) throws Exception {
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(count);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int taskIndex = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.get(taskIndex);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private void assertInventoryReconciles(int initialSeats) {
        assertInventoryReconciles(testShowtimeId, initialSeats);
    }

    private void assertInventoryReconciles(Long showtimeId, int initialSeats) {
        Integer remainingSeats = showtimeRepository.findById(showtimeId).orElseThrow().getAvailableSeats();
        Integer confirmedQuantity = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings "
                        + "WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtimeId);
        Integer confirmedWithoutPayment = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings "
                        + "WHERE showtime_id = ? AND status = 'CONFIRMED' AND payment_ref IS NULL",
                Integer.class, showtimeId);
        assertThat(remainingSeats).isGreaterThanOrEqualTo(0);
        assertThat(remainingSeats + confirmedQuantity).isEqualTo(initialSeats);
        assertThat(confirmedWithoutPayment).isZero();
    }

    @FunctionalInterface
    private interface CheckedIntSupplier {
        int get(int index) throws Exception;
    }
}
