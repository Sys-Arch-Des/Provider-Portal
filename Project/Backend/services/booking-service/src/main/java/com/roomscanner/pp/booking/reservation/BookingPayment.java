package com.roomscanner.pp.booking.reservation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * What CP sees of a booking's payment: the same {@code payment} object in PP-04 (contract §4.5), PP-06b (§4.8) and CP-01
 * (§4.10).
 */
public record BookingPayment(String paymentProvider, String cpPaymentId, String status, String captureReference,
                             String releaseReference, String refundReference, String returnPayoutReference,
                             String returnPayoutStatus, String payoutReference) {

    /** The columns {@link #from} reads, for a query where {@code p} is the {@code payment} table. */
    public static final String COLUMNS = """
            p.payment_provider, p.cp_payment_id, p.status AS payment_status, p.capture_reference,
            p.release_reference, p.refund_reference, p.return_payout_reference, p.payout_reference,
            COALESCE((SELECT o.status FROM payment_operation o
                WHERE o.payment_id = p.payment_id AND o.type = 'RETURN_PAYOUT'
                ORDER BY o.created_at DESC LIMIT 1), 'NOT_REQUIRED') AS return_payout_status
            """;

    public static BookingPayment from(ResultSet row) throws SQLException {
        return new BookingPayment(row.getString("payment_provider"), row.getString("cp_payment_id"),
                row.getString("payment_status"), row.getString("capture_reference"),
                row.getString("release_reference"), row.getString("refund_reference"),
                row.getString("return_payout_reference"), row.getString("return_payout_status"),
                row.getString("payout_reference"));
    }

    /** Only an approved or completed stay can be reviewed (contract D11). */
    public static String reviewEligibility(String bookingStatus) {
        return Set.of("APPROVED", "COMPLETED").contains(bookingStatus) ? "ELIGIBLE" : "NOT_ELIGIBLE";
    }
}
