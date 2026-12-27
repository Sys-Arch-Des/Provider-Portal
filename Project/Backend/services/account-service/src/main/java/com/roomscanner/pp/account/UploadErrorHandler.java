package com.roomscanner.pp.account;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import com.roomscanner.pp.account.ProfileController.ErrorEnvelope;
import com.roomscanner.pp.account.ProfileService.ProfileFailure;

/**
 * Multipart errors (M2-28d logo upload). The body is parsed before Spring chooses a controller, so an
 * {@code @ExceptionHandler} inside {@link ProfileController} never sees these: they need a controller advice.
 */
@RestControllerAdvice
class UploadErrorHandler {

    /** Over {@code spring.servlet.multipart.max-file-size} (6 MB): the same answer as the service's own 5 MB check. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorEnvelope> uploadTooLarge() {
        return ProfileController.respond(ProfileFailure.imageTooLarge());
    }

    /** A multipart body that can't be read, for example one without a boundary. */
    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ErrorEnvelope> unreadableUpload() {
        return ProfileController.respond(ProfileFailure.logoMissing());
    }
}
