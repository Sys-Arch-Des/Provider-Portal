package com.roomscanner.pp.booking.inventory;

import java.time.LocalDate;
import java.util.UUID;
import java.util.stream.Stream;

import com.roomscanner.pp.booking.inventory.InventoryRepository.Snapshot;
import org.springframework.stereotype.Service;

/** PP-08 inventory read. The hold transaction must recheck each night under lock. */
@Service
public class InventoryService {

    public record Night(LocalDate stayDate, int availableQuantity) {}

    private final InventoryRepository inventory;

    InventoryService(InventoryRepository inventory) {
        this.inventory = inventory;
    }

    /** Expand local dates on demand after the shard query has released its JDBC resources. */
    public Stream<Night> forStay(UUID roomId, LocalDate checkIn, LocalDate checkOut) {
        if (roomId == null || checkIn == null || checkOut == null || !checkOut.isAfter(checkIn)) {
            throw new IllegalArgumentException("A room and a positive stay are required");
        }
        Snapshot room = inventory.load(roomId, checkIn, checkOut);
        return checkIn.datesUntil(checkOut).map(date -> new Night(date, available(room, date)));
    }

    private static int available(Snapshot room, LocalDate date) {
        if (!room.open() || (room.from() != null && date.isBefore(room.from()))
                || (room.until() != null && date.isAfter(room.until()))) {
            return 0;
        }
        var day = room.days().get(date);
        if (day == null) {
            return room.quantity();
        }
        int supply = Math.min(room.quantity(), day.total());
        return Math.max(0, supply - day.held() - day.reserved());
    }
}
