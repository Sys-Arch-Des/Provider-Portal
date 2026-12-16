package com.roomscanner.pp.room.listing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One stored image of a room. Uploading comes with PP-ROOM-S05; until then rooms have none. */
@Entity
@Table(name = "room_image")
public class RoomImage {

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
