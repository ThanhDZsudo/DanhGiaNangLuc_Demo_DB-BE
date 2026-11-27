package vn.rikkei.cinemabox.common;

/** Ném ra khi tham số đầu vào không hợp lệ (ví dụ page/size ngoài phạm vi). */
public class BadRequestException extends RuntimeException {

    public BadRequestException(String message) {
        super(message);
    }
}
