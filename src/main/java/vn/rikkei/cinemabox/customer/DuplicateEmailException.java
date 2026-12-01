package vn.rikkei.cinemabox.customer;

public class DuplicateEmailException extends RuntimeException {

    public DuplicateEmailException(String email) {
        super("Email đã tồn tại: " + email);
    }

    public DuplicateEmailException(String email, Throwable cause) {
        super("Email đã tồn tại: " + email, cause);
    }
}
