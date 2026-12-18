package com.roomscanner.pp.discount.domain;

/** The package's current status does not allow this action. The API maps it to 409 with {@link #getCode()}. */
public class PackageStateException extends RuntimeException {

    private final String code;

    public PackageStateException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
