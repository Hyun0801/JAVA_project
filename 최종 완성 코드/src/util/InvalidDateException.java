package util;

public class InvalidDateException extends InputParseException {
    private static final long serialVersionUID = 1L;

    public InvalidDateException(String message) {
        super(message);
    }
}