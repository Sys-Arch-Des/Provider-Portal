package com.roomscanner.pp.discount.service;

import org.springframework.http.HttpStatus;

/** A business error that maps to one HTTP status and one error code. */
public class DiscountException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private DiscountException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static DiscountException notFound(String message) {
        return new DiscountException(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    /** The package or room belongs to another provider. */
    public static DiscountException forbidden(String message) {
        return new DiscountException(HttpStatus.FORBIDDEN, "FORBIDDEN", message);
    }

    /** The action is not allowed in the package's current status. */
    public static DiscountException conflict(String code, String message) {
        return new DiscountException(HttpStatus.CONFLICT, code, message);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
