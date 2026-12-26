-- M2-48b (#155). Read-only. Run on the Booking shard that holds the room:
--   psql "<shard URL>" -v qr=<quoteRequestId> -v order=<orderId> -v room=<roomId> -f joint-checkout-evidence.sql
-- Find the shard first in the directory database:
--   SELECT m.shard_id FROM room_locator l JOIN branch_shard_map m USING (branch_id) WHERE l.room_id = '<roomId>';
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SELECT quote_id, hold_status, expires_at, release_reason, used_by_order_id
  FROM booking_quote WHERE quote_request_id = :'qr';
SELECT decision, error_code, booking_id, decided_at
  FROM order_decision WHERE order_id = :'order';
SELECT booking_id, status, version, created_at, approved_at
  FROM booking WHERE order_id = :'order';
SELECT cp_payment_id, status, right(capture_reference, 4) AS capture_last4
  FROM payment WHERE order_id = :'order';
SELECT stay_date, total_quantity, held_quantity, reserved_quantity
  FROM room_inventory_day WHERE room_id = :'room'::uuid ORDER BY stay_date;
ROLLBACK;
