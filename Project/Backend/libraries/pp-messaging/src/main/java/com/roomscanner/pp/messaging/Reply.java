package com.roomscanner.pp.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.roomscanner.pp.common.error.ErrorCode;
import java.util.Objects;

/** Reply payload: either {@code { "data": ... }} or {@code { "error": Error }} (contract §1.2). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Reply<T>(T data, MessageError error) {

    /** A null {@code data} would serialise to {@code {}}, which CP ignores, so it is refused here. */
    public static <T> Reply<T> ok(T data) {
        return new Reply<>(Objects.requireNonNull(data, "data"), null);
    }

    public static <T> Reply<T> failed(String code, String message, boolean retryable) {
        return new Reply<>(null, new MessageError(code, message, retryable));
    }

    public static <T> Reply<T> failed(ErrorCode code, String message) {
        return failed(code.name(), message, code.retryable());
    }

    /** {@code Error} from the contract: {@code code}, {@code message}, {@code retryable}. */
    public record MessageError(String code, String message, boolean retryable) {
    }
}
