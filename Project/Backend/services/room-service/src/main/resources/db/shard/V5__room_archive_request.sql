-- A provider asked to archive this room at this version, and Booking Service may have closed it for new quotes.
-- The row goes away once the room is archived everywhere, or its next version was published to open it again.
-- No foreign key: the row stays for a moment after the room has moved to room_archive.
CREATE TABLE room_archive_request (
    room_id       uuid         PRIMARY KEY,
    version       bigint       NOT NULL CHECK (version >= 1),
    requested_at  timestamptz  NOT NULL DEFAULT now()
);
