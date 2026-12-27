package com.roomscanner.pp.room.image;

/** Stores image files by key and says where browsers can load them. */
public interface ImageStorage {

    void put(String key, byte[] bytes, String contentType);

    /** Best effort: a file left behind does no harm, so this logs instead of failing. */
    void delete(String key);

    String publicUrl(String key);
}
