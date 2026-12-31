package com.roomscanner.pp.room.web;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.room.archive.BookingCheckUnavailableException;
import com.roomscanner.pp.room.image.ImageProcessingBusyException;
import com.roomscanner.pp.room.image.ImageStorageException;
import com.roomscanner.pp.room.web.ErrorResponse.FieldError;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import org.hibernate.exception.JDBCConnectionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Turns errors into {@link ErrorResponse} with the right status. */
@RestControllerAdvice
class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(RoomServiceException.class)
    ResponseEntity<ErrorResponse> business(RoomServiceException e) {
        return ResponseEntity.status(e.getStatus()).body(ErrorResponse.of(e.getCode(), e.getMessage(), false, e.getFieldErrors()));
    }

    /** Two changes of one room at the same moment: the other one was saved, and this one changed nothing. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ErrorResponse> changedMeanwhile(OptimisticLockingFailureException e) {
        return business(RoomServiceException.versionConflict());
    }

    /** No provider identity: the request did not come through the Gateway. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> missingIdentity(MissingRequestHeaderException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of("UNAUTHORIZED", "Missing header " + e.getHeaderName(), false));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalidBody(MethodArgumentNotValidException e) {
        List<FieldError> errors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> new FieldError(f.getField().replaceFirst("\\[.*", ""), f.getDefaultMessage())) // amenities[]
                .sorted(Comparator.comparing(FieldError::field).thenComparing(FieldError::message))
                .toList();
        return badRequest(errors.stream().map(f -> f.field() + " " + f.message()).collect(Collectors.joining("; ")),
                errors);
    }

    /** A path or header value that is not a UUID. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> badValue(MethodArgumentTypeMismatchException e) {
        return badRequest(e.getName() + " is not valid");
    }

    /** Broken JSON, or a field with the wrong type, for example an unknown room type. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e) {
        if (e.getCause() instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
            String field = mapping.getPath().get(0).getFieldName();
            return badRequest(field + " is not valid", List.of(new FieldError(field, "is not valid")));
        }
        return badRequest("Request body is not valid JSON");
    }

    /** Larger than spring.servlet.multipart.max-file-size, refused before the service sees it. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorResponse> uploadTooLarge(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ErrorResponse.of("IMAGE_TOO_LARGE", "The image is too large", false));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    ResponseEntity<ErrorResponse> missingPart(MissingServletRequestPartException e) {
        return badRequest(e.getRequestPartName() + " is required");
    }

    /** Object storage can't be reached: nothing was saved, so the upload can be tried again. */
    @ExceptionHandler(ImageStorageException.class)
    ResponseEntity<ErrorResponse> storageDown(ImageStorageException e) {
        log.error("Room image storage is unavailable", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ErrorResponse.of(ErrorCode.TEMPORARILY_UNAVAILABLE.name(), "Try again later", true));
    }

    /** Without Booking Service's answer a room is never archived. */
    @ExceptionHandler(BookingCheckUnavailableException.class)
    ResponseEntity<ErrorResponse> bookingsUnknown(BookingCheckUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ErrorResponse.of(ErrorCode.TEMPORARILY_UNAVAILABLE.name(),
                        "The room's bookings can't be checked right now, so it was not archived", true));
    }

    /** Every image-processing slot is taken: protects the service's memory. */
    @ExceptionHandler(ImageProcessingBusyException.class)
    ResponseEntity<ErrorResponse> imagesBusy(ImageProcessingBusyException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ErrorResponse.of(ErrorCode.TEMPORARILY_UNAVAILABLE.name(),
                        "Busy processing images, try again shortly", true));
    }

    /** The directory or a shard can't be reached, or stopped answering. Hibernate's own type comes from a lazy load. */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class,
            JDBCConnectionException.class})
    ResponseEntity<ErrorResponse> databaseDown(RuntimeException e) {
        log.error("A Room database is unavailable", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ErrorResponse.of(ErrorCode.TEMPORARILY_UNAVAILABLE.name(), "Try again later", true));
    }

    private static ResponseEntity<ErrorResponse> badRequest(String message) {
        return badRequest(message, List.of());
    }

    private static ResponseEntity<ErrorResponse> badRequest(String message, List<FieldError> fieldErrors) {
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(ErrorCode.VALIDATION_ERROR.name(), message, false, fieldErrors));
    }
}
