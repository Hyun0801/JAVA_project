package util;

// '2월 30일', '20260230'처럼 형식은 맞지만 달력에 존재하지 않는 날짜일 때 던지는 예외
public class InvalidDateException extends InputParseException {
    private static final long serialVersionUID = 1L;

    public InvalidDateException(String message) {
        super(message);
    }
}
