package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.BranchService;
import com.roomscanner.pp.room.branch.CityCatalog;
import com.roomscanner.pp.room.image.ImageProcessor;
import com.roomscanner.pp.room.image.ImageStorage;
import com.roomscanner.pp.room.image.RoomImageProperties;
import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import com.roomscanner.pp.room.shard.RoomDirectory.Route;
import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Adds and removes room images (PP-ROOM-S05). The files go to object storage first and the rows after, in one
 * shard transaction with the room's new version and its room.upserted event. If that transaction fails before its
 * commit the files are deleted again; a removed image's files are deleted after its row is gone.
 */
@Service
public class RoomImageService {

    static final String WEBP = "image/webp";

    private final RoomService roomService;
    private final Shards shards;
    private final BranchService branches;
    private final CityCatalog cities;
    private final RoomRepository rooms;
    private final RoomImageRepository images;
    private final RoomEventOutbox outbox;
    private final ImageProcessor processor;
    private final ImageStorage storage;
    private final RoomImageProperties properties;

    RoomImageService(RoomService roomService, Shards shards, BranchService branches, CityCatalog cities,
                     RoomRepository rooms, RoomImageRepository images, RoomEventOutbox outbox,
                     ImageProcessor processor, ImageStorage storage, RoomImageProperties properties) {
        this.roomService = roomService;
        this.shards = shards;
        this.branches = branches;
        this.cities = cities;
        this.rooms = rooms;
        this.images = images;
        this.outbox = outbox;
        this.processor = processor;
        this.storage = storage;
        this.properties = properties;
    }

    /** Adds the image after the room's other images; the first image of a room is its cover. */
    public RoomView add(UUID providerId, UUID roomId, byte[] upload) {
        Route route = roomService.requireOwned(providerId, roomId);
        if (upload.length == 0) {
            throw RoomServiceException.invalid("file is empty");
        }
        if (upload.length > properties.maxSize().toBytes()) {
            throw RoomServiceException.imageTooLarge(properties.maxSize().toBytes());
        }
        // Checked before the slow work, and again in the transaction.
        if (shards.read(route.countryCode(), () -> images.countByRoomId(roomId)) >= properties.maxPerRoom()) {
            throw RoomServiceException.imageLimitReached(properties.maxPerRoom());
        }
        ImageProcessor.Processed processed = processor.process(upload);

        UUID imageId = UUID.randomUUID();
        String key = "rooms/" + roomId + "/" + imageId + ".webp";
        String thumbKey = RoomImage.thumbKey(key);
        var committing = new AtomicBoolean();
        storage.put(key, processed.image().bytes(), WEBP);
        try {
            storage.put(thumbKey, processed.thumb().bytes(), WEBP);
            return shards.write(route.countryCode(), () -> {
                int count = (int) images.countByRoomId(roomId);
                if (count >= properties.maxPerRoom()) {
                    throw RoomServiceException.imageLimitReached(properties.maxPerRoom());
                }
                Instant now = now();
                images.saveAndFlush(new RoomImage(imageId, roomId, key, storage.publicUrl(key),
                        storage.publicUrl(thumbKey), count, processed.image().width(), processed.image().height(),
                        processed.image().bytes().length, now));
                RoomView view = changed(roomId, now);
                committing.set(true);
                return view;
            });
        } catch (RuntimeException e) {
            // A commit that got no answer may still have saved the row. An unused file does no harm, a missing one does.
            if (!committing.get()) {
                storage.delete(key);
                storage.delete(thumbKey);
            }
            if (e instanceof DataIntegrityViolationException
                    && !shards.read(route.countryCode(), () -> rooms.existsById(roomId))) {
                throw RoomService.notFound(); // archived during the upload, so the image has no room to refer to
            }
            throw e;
        }
    }

    /** Removes the image; the images after it move up, so the next one becomes the cover when the first goes. */
    public RoomView remove(UUID providerId, UUID roomId, UUID imageId) {
        Route route = roomService.requireOwned(providerId, roomId);
        RoomImage[] removed = new RoomImage[1];
        RoomView view = shards.write(route.countryCode(), () -> {
            // The room before its images, the order in which archiving locks them. The other order can deadlock.
            rooms.lock(roomId).orElseThrow(RoomService::notFound);
            List<RoomImage> current = images.findByRoomIdOrderBySortOrder(roomId);
            RoomImage image = current.stream().filter(i -> i.getImageId().equals(imageId)).findFirst()
                    .orElseThrow(() -> RoomServiceException.notFound("Image not found"));
            images.delete(image);
            int order = 0;
            for (RoomImage other : current) {
                if (other != image) {
                    other.moveTo(order++);
                }
            }
            images.flush();
            removed[0] = image;
            return changed(roomId, now());
        });
        storage.delete(removed[0].getObjectKey());
        storage.delete(RoomImage.thumbKey(removed[0].getObjectKey()));
        return view;
    }

    /** Loads the room after the image rows are flushed, so its images are read fresh, then publishes it. */
    private RoomView changed(UUID roomId, Instant now) {
        Room room = rooms.findById(roomId).orElseThrow(RoomService::notFound);
        room.touch(now);
        rooms.saveAndFlush(room);
        Branch branch = branches.load(room.getBranchId());
        outbox.roomUpserted(room, branch, cities.require(branch.getCityCode()));
        return RoomView.from(room);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
