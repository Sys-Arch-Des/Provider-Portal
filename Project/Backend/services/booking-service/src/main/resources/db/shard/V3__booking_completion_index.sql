-- StayCompletion looks for approved bookings whose check-out day is over. Finished ones leave the index.
CREATE INDEX booking_stay_end_idx ON booking (check_out, booking_id) WHERE status = 'APPROVED';
