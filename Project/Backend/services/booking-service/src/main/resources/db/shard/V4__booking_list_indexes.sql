-- BookingList (PP-06a) reads one customer's bookings in this order, page by page.
CREATE INDEX booking_customer_idx ON booking (platform_code, customer_id, check_in DESC, booking_id);

-- Every booking CP sees carries its latest return payout, so the list looks here once for each row.
CREATE INDEX payment_operation_payment_idx ON payment_operation (payment_id);
