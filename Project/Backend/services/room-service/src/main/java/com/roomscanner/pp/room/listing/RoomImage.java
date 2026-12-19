package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.shard.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * One stored image of a room (PP-ROOM-S05). The file is a WebP at {@code objectKey} and its thumbnail at
 * {@link #thumbKey(String)}; the sort order runs 0, 1, 2 … without gaps, and 0 is the cover.
 */
@Entity
@Table(name = "room_image")
public class RoomImage extends AssignedIdEntity {

    @Id
    @Column(name = "image_id")
    private UUID imageId;

    @Column(name = "room_id", nullable = false)
    private UUID roomId;

    @Column(name = "object_key", nullable = false, length = 300)
    private String objectKey;

    @Column(name = "public_url", nullable = false, length = 500)
    private String publicUrl;

    @Column(name = "thumb_url", nullable = false, length = 500)
    private String thumbUrl;

    /** 0 is the cover. */
    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "width_px", nullable = false)
    private int widthPx;

    @Column(name = "height_px", nullable = false)
    private int heightPx;

    @Column(name = "size_bytes", nullable = false)
    private int sizeBytes;

    @Column(name = "alt_text", length = 300)
    private String altText;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected RoomImage() {
        // for JPA
    }

    RoomImage(UUID imageId, UUID roomId, String objectKey, String publicUrl, String thumbUrl, int sortOrder,
              int widthPx, int heightPx, int sizeBytes, Instant createdAt) {
        this.imageId = imageId;
        this.roomId = roomId;
        this.objectKey = objectKey;
        this.publicUrl = publicUrl;
        this.thumbUrl = thumbUrl;
        this.sortOrder = sortOrder;
        this.widthPx = widthPx;
        this.heightPx = heightPx;
        this.sizeBytes = sizeBytes;
        this.createdAt = createdAt;
    }

    /** Where the thumbnail of the image at {@code objectKey} is stored. */
    static String thumbKey(String objectKey) {
        return objectKey.replaceFirst("\\.webp$", "") + "-thumb.webp";
    }

    @Override
    public UUID getId() {
        return imageId;
    }

    public UUID getImageId() {
        return imageId;
    }

    public UUID getRoomId() {
        return roomId;
    }

    public String getObjectKey() {
        return objectKey;
    }

    void moveTo(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    public String getPublicUrl() {
        return publicUrl;
    }

    public String getThumbUrl() {
        return thumbUrl;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public String getAltText() {
        return altText;
    }
}
