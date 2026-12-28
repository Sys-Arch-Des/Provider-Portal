package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Asks Booking Service whether a room has active bookings (PP-BOOKING-CHECK). When it has none, Booking closes the room
 * for new quotes before it answers.
 */
@Component
class BookingCheck {

    /** PP-internal, so not in {@code KafkaOperations}. Booking Service has the same names. */
    static final KafkaOperation CHECK = new KafkaOperation("PP-BOOKING-CHECK",
            "pp.booking.check.request", "booking.check.request", "pp.booking.check.response", "booking.check.response");

    /** Booking may not have the room's last change yet; the outbox needs about a second. So it is asked again. */
    private static final Duration LIMIT = Duration.ofSeconds(6);
    private static final Duration ATTEMPT = Duration.ofSeconds(2);
    private static final Duration PAUSE = Duration.ofMillis(300);

    private static final Logger log = LoggerFactory.getLogger(BookingCheck.class);

    /** @param closed Booking takes no new quotes for this version of the room, so it may be archived */
    record Answer(UUID roomId, Long sourceVersion, Boolean closed, Integer activeBookings, Integer activeHolds) {

        private boolean answers(UUID room, long version) {
            return room.equals(roomId) && sourceVersion != null && sourceVersion == version && closed != null
                    && activeBookings != null && activeHolds != null;
        }
    }

    private final RequestReplyClient requests;

    BookingCheck(RequestReplyClient requests) {
        this.requests = requests;
    }

    /**
     * Blocks for about 8 s at most. Do not call it inside a database transaction.
     *
     * @throws BookingCheckUnavailableException Booking gave no usable answer. It may still have closed the room.
     */
    Answer ask(UUID room, long version) {
        long end = System.nanoTime() + LIMIT.toNanos();
        String problem;
        try {
            do {
                RequestOutcome<Answer> outcome = send(room, version);
                if (outcome instanceof RequestOutcome.Success<Answer> reply && reply.data() != null
                        && reply.data().answers(room, version)) {
                    return reply.data();
                }
                problem = switch (outcome) {
                    case null -> "no reply in time";
                    case RequestOutcome.Unknown<Answer> none -> "no reply in time";
                    case RequestOutcome.ErrorReply<Answer> reply -> reply.error().code();
                    case RequestOutcome.Success<Answer> reply -> "a reply about something else";
                };
                Thread.sleep(PAUSE);
            } while (System.nanoTime() < end);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            problem = "interrupted";
        } catch (ExecutionException | IllegalStateException e) {
            problem = e.toString(); // a reply that does not fit, or the messaging client is closed
        }
        log.warn("Booking Service did not say whether room {} is free: {}", room, problem);
        throw new BookingCheckUnavailableException();
    }

    /** Null when the client itself did not end in time: right after a start it can wait for the reply listener. */
    private RequestOutcome<Answer> send(UUID room, long version) throws InterruptedException, ExecutionException {
        var reply = requests.request(CHECK, room.toString(), Map.of("roomId", room, "sourceVersion", version),
                Answer.class, new RetryPolicy(0, ATTEMPT));
        try {
            return reply.get(ATTEMPT.plusMillis(200).toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        }
    }
}
