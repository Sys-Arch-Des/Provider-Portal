package com.roomscanner.pp.room.image;

/** The object storage can't be reached or refused the request. */
public class ImageStorageException extends RuntimeException {

    public ImageStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
