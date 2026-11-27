package vn.rikkei.cinemabox.showtime;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;

/** Xử lý nghiệp vụ tra cứu suất chiếu trong transaction để nạp đủ quan hệ LAZY. */
@Service
@Transactional(readOnly = true)
public class ShowtimeService {

    private final ShowtimeRepository showtimeRepository;

    public ShowtimeService(ShowtimeRepository showtimeRepository) {
        this.showtimeRepository = showtimeRepository;
    }

    public ShowtimeResponse getById(Long id) {
        Showtime showtime = showtimeRepository.findDetailById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + id));
        return ShowtimeResponse.from(showtime);
    }
}
