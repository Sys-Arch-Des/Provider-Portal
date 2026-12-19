package com.roomscanner.pp.room.image;

/** Too many uploads are being processed at once: nothing was saved, the upload can be tried again. */
public class ImageProcessingBusyException extends RuntimeException {

    public ImageProcessingBusyException() {
        super("Too many images are being processed; try again shortly");
    }
}
