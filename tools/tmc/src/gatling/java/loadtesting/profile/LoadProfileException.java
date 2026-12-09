package loadtesting.profile;

public class LoadProfileException extends RuntimeException {
    public LoadProfileException(String message) {
        super(message);
    }

    public LoadProfileException(String message, Throwable cause) {
        super(message, cause);
    }
}
