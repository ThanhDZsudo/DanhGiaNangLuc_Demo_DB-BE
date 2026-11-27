package vn.rikkei.cinemabox.common;

/** Ném ra khi dữ liệu duy nhất bị trùng (ví dụ email đã tồn tại). */
public class DuplicateException extends RuntimeException {

    public DuplicateException(String message) {
        super(message);
    }
}
