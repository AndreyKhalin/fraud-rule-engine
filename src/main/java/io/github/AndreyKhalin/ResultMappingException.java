package io.github.AndreyKhalin;

final class ResultMappingException extends RuntimeException {
    ResultMappingException(String message, Throwable cause) {
        super(message, cause);
    }

    ResultMappingException(String message) {
        super(message);
    }
}
