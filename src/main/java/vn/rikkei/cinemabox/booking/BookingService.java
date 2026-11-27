package vn.rikkei.cinemabox.booking;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.payment.PaymentGateway;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Xử lý đặt vé và huỷ vé an toàn khi nhiều luồng chạy đồng thời.
 * Khoá theo từng showtimeId bên ngoài transaction giúp không giữ kết nối DB khi chờ khoá,
 * còn PESSIMISTIC_WRITE và TransactionTemplate đảm bảo tính nguyên tử và hoàn tác khi thanh toán lỗi.
 */
@Service
public class BookingService {

    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";

    private final BookingRepository bookingRepository;
    private final CustomerRepository customerRepository;
    private final ShowtimeRepository showtimeRepository;
    private final PaymentGateway paymentGateway;
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<Long, ReentrantLock> showtimeLocks = new ConcurrentHashMap<>();

    public BookingService(
            BookingRepository bookingRepository,
            CustomerRepository customerRepository,
            ShowtimeRepository showtimeRepository,
            PaymentGateway paymentGateway,
            PlatformTransactionManager transactionManager) {
        this.bookingRepository = bookingRepository;
        this.customerRepository = customerRepository;
        this.showtimeRepository = showtimeRepository;
        this.paymentGateway = paymentGateway;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BookingResponse create(CreateBookingRequest req) {
        ReentrantLock lock = lockForShowtime(req.showtimeId());
        lock.lock();
        try {
            return transactionTemplate.execute(status -> {
                Customer customer = customerRepository.findById(req.customerId())
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Không tìm thấy khách hàng id=" + req.customerId()));
                Showtime showtime = showtimeRepository.findByIdForUpdate(req.showtimeId())
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Không tìm thấy suất chiếu id=" + req.showtimeId()));

                int available = showtime.getAvailableSeats();
                if (available < req.quantity()) {
                    throw new NotEnoughSeatsException(
                            "Suất chiếu id=" + req.showtimeId() + " chỉ còn " + available + " ghế");
                }

                long baseAmount = showtime.getPrice() * req.quantity();
                long totalAmount = "GOLD".equals(customer.getMemberLevel())
                        ? (baseAmount * 9L) / 10L
                        : baseAmount;

                // Trừ ghế trước trong transaction để chứng minh rollback hoàn tác nếu charge() ném PaymentFailedException.
                showtime.setAvailableSeats(available - req.quantity());

                String paymentRef = paymentGateway.charge(customer.getId(), totalAmount);

                Booking booking = new Booking();
                booking.setCustomer(customer);
                booking.setShowtime(showtime);
                booking.setQuantity(req.quantity());
                booking.setTotalAmount(totalAmount);
                booking.setStatus(STATUS_CONFIRMED);
                booking.setPaymentRef(paymentRef);

                Booking saved = bookingRepository.save(booking);
                return BookingResponse.from(saved);
            });
        } finally {
            lock.unlock();
        }
    }

    public BookingResponse cancel(Long bookingId) {
        Long showtimeId = bookingRepository.findShowtimeIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn đặt vé id=" + bookingId));

        ReentrantLock lock = lockForShowtime(showtimeId);
        lock.lock();
        try {
            return transactionTemplate.execute(status -> {
                Booking booking = bookingRepository.findDetailById(bookingId)
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn đặt vé id=" + bookingId));

                if (!STATUS_CONFIRMED.equals(booking.getStatus())) {
                    throw new InvalidStateException(
                            "Đơn đặt vé id=" + bookingId + " đang ở trạng thái " + booking.getStatus() + ", không thể huỷ");
                }

                Showtime showtime = showtimeRepository.findByIdForUpdate(showtimeId)
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + showtimeId));

                showtime.setAvailableSeats(showtime.getAvailableSeats() + booking.getQuantity());
                booking.setStatus(STATUS_CANCELLED);
                return BookingResponse.from(booking);
            });
        } finally {
            lock.unlock();
        }
    }

    private ReentrantLock lockForShowtime(Long showtimeId) {
        return showtimeLocks.computeIfAbsent(showtimeId, id -> new ReentrantLock(true));
    }
}
