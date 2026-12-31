package com.roomscanner.pp.room.web;

import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.room.web.ErrorResponse.FieldError;
import java.util.List;
import org.springframework.http.HttpStatus;

/** A business error that maps to one HTTP status and one error code. */
public class RoomServiceException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<FieldError> fieldErrors;

    private RoomServiceException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    private RoomServiceException(HttpStatus status, String code, String message, List<FieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = fieldErrors;
    }

    public static RoomServiceException invalid(String message) {
        return new RoomServiceException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR.name(), message);
    }

    /** One wrong field; {@code problem} reads after its name, as in "quantity must be greater than 0". */
    public static RoomServiceException invalid(String field, String problem) {
        return new RoomServiceException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR.name(),
                field + " " + problem, List.of(new FieldError(field, problem)));
    }

    public static RoomServiceException versionRequired() {
        return new RoomServiceException(HttpStatus.PRECONDITION_REQUIRED, "VERSION_REQUIRED",
                "Send the room version you edited in If-Match");
    }

    /** Someone else saved the room after the caller read it. */
    public static RoomServiceException versionConflict() {
        return new RoomServiceException(HttpStatus.CONFLICT, "VERSION_CONFLICT",
                "The room was changed somewhere else. Load it again to see the latest version");
    }

    /** Another request archives this room right now, or stopped halfway and is settled within two minutes. */
    public static RoomServiceException archiveInProgress() {
        return new RoomServiceException(HttpStatus.CONFLICT, "ARCHIVE_IN_PROGRESS",
                "This room is already being archived. Look again in a minute");
    }

    public static RoomServiceException roomHasBookings(int bookings) {
        return new RoomServiceException(HttpStatus.CONFLICT, "ROOM_HAS_BOOKINGS",
                "The room has " + (bookings == 1 ? "1 booking that has" : bookings + " bookings that have")
                        + " not ended. Archive it after the stay, or cancel the booking first");
    }

    /** A guest holds the room for a quote (ten minutes at most) and may still pay for it. */
    public static RoomServiceException roomBeingBooked() {
        return new RoomServiceException(HttpStatus.CONFLICT, "ROOM_BEING_BOOKED",
                "A guest is booking this room right now. Try again in about ten minutes");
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

    public List<FieldError> getFieldErrors() {
        return fieldErrors;
    }
}
