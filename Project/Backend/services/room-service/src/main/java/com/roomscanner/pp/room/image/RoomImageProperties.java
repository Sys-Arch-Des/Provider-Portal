package com.roomscanner.pp.room.image;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Room images (PP-ROOM-S05): where they are stored and how they are processed.
 *
 * @param endpoint      the object storage (MinIO, S3 API) the service talks to
 * @param publicBaseUrl where browsers load the images from: the bucket's URL, without a trailing slash
 * @param maxSize       the largest upload accepted
 * @param maxPerRoom    images a room can have
 * @param width         stored images are at most this wide
 * @param thumbWidth    thumbnails are this wide (or narrower when the photo is)
 * @param quality       WebP quality, 0 to 1
 * @param maxConcurrent uploads processed at the same time; each takes up to about 70 MB while it runs
 * @param busyWait      how long an upload waits for its turn before it gets 503
 */
@ConfigurationProperties("room.images")
public record RoomImageProperties(
        String endpoint,
        String accessKey,
        String secretKey,
        @DefaultValue("room-images") String bucket,
        String publicBaseUrl,
        @DefaultValue("10MB") DataSize maxSize,
        @DefaultValue("10") int maxPerRoom,
        @DefaultValue("1600") int width,
        @DefaultValue("400") int thumbWidth,
        @DefaultValue("0.8") float quality,
        @DefaultValue("2") int maxConcurrent,
        @DefaultValue("3s") Duration busyWait) {

    public RoomImageProperties {
        Objects.requireNonNull(endpoint, "room.images.endpoint is required");
        Objects.requireNonNull(publicBaseUrl, "room.images.public-base-url is required");
        publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
        if (maxPerRoom < 1 || width < 1 || thumbWidth < 1 || quality <= 0 || quality > 1 || maxConcurrent < 1
                || busyWait == null || busyWait.isNegative()) {
            throw new IllegalArgumentException("room.images has an invalid limit, size, quality or concurrency");
        }
    }
}
