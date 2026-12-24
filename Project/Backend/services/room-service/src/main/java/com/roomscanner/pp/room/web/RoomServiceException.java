package com.roomscanner.pp.room.web;

import com.roomscanner.pp.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** A business error that maps to one HTTP status and one error code. */
public class RoomServiceException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private RoomServiceException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static RoomServiceException invalid(String message) {
        return new RoomServiceException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR.name(), message);
    }

    /** The branch or room belongs to another provider. */
    public static RoomServiceException forbidden(String message) {
        return new RoomServiceException(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.name(), message);
    }

    public static RoomServiceException notFound(String message) {
        return new RoomServiceException(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    public static RoomServiceException cityOutsideSubregion(String cityCode) {
        return new RoomServiceException(HttpStatus.UNPROCESSABLE_ENTITY, "CITY_OUTSIDE_SUBREGION",
                "City " + cityCode + " is not one of the agreed cities");
    }

    public static RoomServiceException imageTooLarge(long maxBytes) {
        return new RoomServiceException(HttpStatus.PAYLOAD_TOO_LARGE, "IMAGE_TOO_LARGE",
                "The image must be " + (maxBytes / (1024 * 1024)) + " MB or smaller");
    }

    public static RoomServiceException imageLimitReached(int maxPerRoom) {
        return new RoomServiceException(HttpStatus.CONFLICT, "IMAGE_LIMIT_REACHED",
                "A room can have at most " + maxPerRoom + " images");
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
