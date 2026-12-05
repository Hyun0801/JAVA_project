package util;

// 사용자 입력(문장/날짜/금액)을 해석할 수 없을 때 던지는 예외. 메시지는 그대로 사용자에게 보여줄 수 있는 안내문이다.
public class InputParseException extends Exception {
    private static final long serialVersionUID = 1L;

    public InputParseException(String message) {
        super(message);
    }
}
