package com.roomscanner.pp.room.image;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Object storage for the API tests, in memory. MinioImageStorage itself is checked by the local run against a
 * real MinIO (see the room-service README), because no MinIO image can be pulled in the test environment.
 */
public class InMemoryImageStorage implements ImageStorage {

    public final Map<String, byte[]> files = new ConcurrentHashMap<>();
    public volatile boolean down;

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        if (down) {
            throw new ImageStorageException("storage is down", new IllegalStateException());
        }
        files.put(key, bytes);
    }

    @Override
    public void delete(String key) {
        files.remove(key);
    }

    @Override
    public String publicUrl(String key) {
        return "http://images.test/room-images/" + key;
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {

        @Bean
        @Primary
        InMemoryImageStorage inMemoryImageStorage() {
            return new InMemoryImageStorage();
        }
    }
}
