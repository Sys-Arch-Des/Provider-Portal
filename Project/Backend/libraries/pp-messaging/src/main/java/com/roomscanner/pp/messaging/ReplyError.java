package com.roomscanner.pp.messaging;

/** {@code Error} from the contract (§1.2): {@code code}, {@code message}, {@code retryable}. Same shape as CP's {@code ReplyError}. */
public record ReplyError(String code, String message, boolean retryable) {
}
