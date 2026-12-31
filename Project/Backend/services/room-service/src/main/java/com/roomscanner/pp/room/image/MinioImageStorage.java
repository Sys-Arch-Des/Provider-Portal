package com.roomscanner.pp.room.image;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketPolicyArgs;
import java.io.ByteArrayInputStream;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Room images in S3 storage, through the MinIO client (report §3.3: object storage under the {@code rooms/} prefix).
 * The bucket is made on the first upload, readable by anyone, so the service starts even while the storage is down
 * and browsers (and the Customer Portal, through Search) load the images straight from storage.
 */
@Component
class MinioImageStorage implements ImageStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioImageStorage.class);

    private final MinioClient client;
    private final String bucket;
    private final String publicBaseUrl;
    private volatile boolean bucketReady;

    MinioImageStorage(RoomImageProperties properties) {
        MinioClient.Builder builder = MinioClient.builder().endpoint(properties.endpoint());
        if (hasText(properties.accessKey()) && hasText(properties.secretKey())) {
            builder.credentials(properties.accessKey(), properties.secretKey());
        } else {
            // Rooms and branches still work; uploads answer 503 until the keys are set.
            log.warn("room.images.access-key or secret-key is not set: room image uploads will fail");
        }
        this.client = builder.build();
        this.bucket = properties.bucket();
        this.publicBaseUrl = properties.publicBaseUrl();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        try {
            ensureBucket();
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
                    .contentType(contentType)
                    .headers(Map.of("Cache-Control", "public, max-age=31536000, immutable"))
                    .build());
        } catch (Exception e) {
            throw new ImageStorageException("Could not store " + key, e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (Exception e) {
            log.warn("Could not delete image {} from object storage; it is left behind", key, e);
        }
    }

    @Override
    public String publicUrl(String key) {
        return publicBaseUrl + "/" + key;
    }

    private void ensureBucket() throws Exception {
        if (bucketReady) {
            return;
        }
        synchronized (this) {
            if (bucketReady) {
                return;
            }
            if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
            // Anyone may read the room images; only the service can write.
            String policy = """
                    {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},\
                    "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/rooms/*"]}]}""".formatted(bucket);
            client.setBucketPolicy(SetBucketPolicyArgs.builder().bucket(bucket).config(policy).build());
            bucketReady = true;
        }
    }
}
