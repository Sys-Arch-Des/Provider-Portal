package com.roomscanner.pp.room.image;

import com.luciad.imageio.webp.WebPReadParam;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * Turns an uploaded room photo into what is stored (PP-ROOM-S05): the type is checked by the file's content,
 * the photo is turned upright from its EXIF orientation, and it is drawn again into a new image, so no
 * metadata (EXIF, GPS, camera) is kept. The result is a WebP at most {@code width} px wide and a WebP
 * thumbnail {@code thumbWidth} px wide. A smaller photo is not enlarged.
 *
 * <p>Memory: a 10 MB file can hold a 50-megapixel image, about 200 MB once decoded. So the image is decoded
 * already shrunk, to about twice the stored width and never more than {@link #DECODE_BUDGET_PIXELS}, and at
 * most {@code maxConcurrent} uploads are processed at once; the next one waits {@code busyWait}, then gets 503.
 *
 * <p>Time: the pixel limit does not limit decoding time. A small crafted JPEG can keep the decoder busy with many
 * scans or many metadata segments, so both are limited ({@link #MAX_JPEG_SCANS},
 * {@link #MAX_JPEG_METADATA_SEGMENTS}). Both are checked before a processing slot is taken, so such a file does
 * not hold up other uploads. Account Service has the same checks for logos, in {@code LogoImages}.
 */
@Component
public class ImageProcessor {

    /** Refuses images that would take too much memory to decode, for example a crafted 50000 x 50000 PNG. */
    static final long MAX_PIXELS = 50_000_000L;

    /** The most pixels one upload is decoded to: about 32 MB as RGB. A 6000 x 4000 photo becomes 3000 x 2000. */
    static final long DECODE_BUDGET_PIXELS = 8_000_000L;

    /**
     * Refuses a progressive JPEG that repeats a tiny scan: the decoder goes over the whole image for each one.
     * A normal progressive JPEG has about 10.
     */
    static final int MAX_JPEG_SCANS = 20;

    /**
     * Refuses a JPEG with many APP1 or APP2 segments. The JDK decoder goes over all earlier ones for every new one,
     * so the time grows with the square of their number. An empty one is only 4 bytes; ordinary photos have about 10.
     */
    static final int MAX_JPEG_METADATA_SEGMENTS = 1_000;

    private final RoomImageProperties properties;
    /** Package-private so tests can take the permits and see the busy answer. */
    final Semaphore permits;

    public ImageProcessor(RoomImageProperties properties) {
        this.properties = properties;
        this.permits = new Semaphore(properties.maxConcurrent(), true);
        ImageIO.setUseCache(false); // work in memory, no temporary files
    }

    public record Output(byte[] bytes, int width, int height) {
    }

    public record Processed(Output image, Output thumb) {
    }

    public Processed process(byte[] upload) {
        ImageType type = ImageType.sniff(upload);
        if (type == null) {
            throw RoomServiceException.invalid("Use a JPEG, PNG or WebP image");
        }
        if (type == ImageType.JPEG && JpegLimits.exceeded(upload)) {
            throw unreadable();
        }
        acquire();
        try {
            int orientation = type == ImageType.JPEG ? ExifOrientation.read(upload) : 1;
            BufferedImage decoded = decode(upload, type, orientation);
            BufferedImage upright = ExifOrientation.apply(decoded, orientation);
            BufferedImage image = scaleToWidth(upright, properties.width());
            BufferedImage thumb = scaleToWidth(image, properties.thumbWidth());
            return new Processed(encode(image), encode(thumb));
        } finally {
            permits.release();
        }
    }

    private void acquire() {
        try {
            if (!permits.tryAcquire(properties.busyWait().toMillis(), TimeUnit.MILLISECONDS)) {
                throw new ImageProcessingBusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ImageProcessingBusyException();
        }
    }

    /**
     * Every n-th pixel in each direction is read, so the decoded image is about twice the stored width
     * (once turned upright) and within the budget. 1 for a photo that is small already.
     */
    int sampleStep(int width, int height, int orientation) {
        int uprightWidth = orientation >= 5 ? height : width;
        int forWidth = Math.max(1, uprightWidth / (2 * properties.width()));
        int forBudget = (int) Math.ceil(Math.sqrt((double) width * height / DECODE_BUDGET_PIXELS));
        return Math.max(forWidth, Math.max(1, forBudget));
    }

    /** Package-private for tests: the image as decoded, before it is turned and scaled. */
    BufferedImage decode(byte[] upload, ImageType type, int orientation) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw unreadable();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * height > MAX_PIXELS) {
                    throw RoomServiceException.invalid("The image is too large: use one under 50 megapixels");
                }
                int step = sampleStep(width, height, orientation);
                ImageReadParam param;
                if (type == ImageType.WEBP) {
                    // The WebP reader ignores source subsampling; libwebp scales while decoding instead.
                    WebPReadParam webp = new WebPReadParam();
                    if (step > 1) {
                        webp.setUseScaling(true);
                        webp.setScaledWidth(Math.max(1, width / step));
                        webp.setScaledHeight(Math.max(1, height / step));
                    }
                    param = webp;
                } else {
                    param = reader.getDefaultReadParam();
                    param.setSourceSubsampling(step, step, 0, 0);
                }
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof RoomServiceException business) {
                throw business;
            }
            throw unreadable();
        }
    }

    /** Draws into a plain RGB image on white: drops metadata, transparency and unusual colour models. */
    static BufferedImage scaleToWidth(BufferedImage source, int maxWidth) {
        int width = Math.min(source.getWidth(), maxWidth);
        int height = Math.max(1, Math.round(source.getHeight() * (width / (float) source.getWidth())));
        BufferedImage current = source;
        // Halve in steps first: one big bilinear step skips pixels and looks rough.
        while (current.getWidth() / 2 >= width) {
            current = draw(current, current.getWidth() / 2, Math.max(1, current.getHeight() / 2));
        }
        return draw(current, width, height);
    }

    private static BufferedImage draw(BufferedImage source, int width, int height) {
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private Output encode(BufferedImage image) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByMIMEType("image/webp");
        if (!writers.hasNext()) {
            throw new IllegalStateException("No WebP encoder: webp-imageio is missing");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionType("Lossy");
            param.setCompressionQuality(properties.quality());
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode WebP", e);
        } finally {
            writer.dispose();
        }
        return new Output(bytes.toByteArray(), image.getWidth(), image.getHeight());
    }

    private static RoomServiceException unreadable() {
        return RoomServiceException.invalid("The image could not be read: use a JPEG, PNG or WebP photo");
    }

    enum ImageType {
        JPEG, PNG, WEBP;

        /** By the first bytes of the file, not its name or the type the browser sent. */
        static ImageType sniff(byte[] b) {
            if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
                return JPEG;
            }
            if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                    && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
                return PNG;
            }
            if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
                return WEBP;
            }
            return null;
        }
    }

    /**
     * Counts the parts of a JPEG that make the decoder slow, without decoding anything. Every position of the file is
     * checked. Walking the segments by their lengths is not safe: the decoder reads on past markers that such a walk
     * would trust (a fake segment, a length below 2, an early end marker), so parts could be decoded but not counted.
     */
    static final class JpegLimits {

        private JpegLimits() {
        }

        static boolean exceeded(byte[] jpeg) {
            return scans(jpeg) > MAX_JPEG_SCANS || metadataSegments(jpeg) > MAX_JPEG_METADATA_SEGMENTS;
        }

        /**
         * A scan can only start at {@code FF DA} with a length of {@code 6 + 2n} and {@code n} components, 1 to 4; the
         * decoder refuses any other. Checking both keeps {@code FF DA} that occurs by chance in metadata from counting.
         */
        static int scans(byte[] b) {
            int scans = 0;
            for (int i = 2; i + 4 < b.length; i++) {
                if ((b[i] & 0xFF) != 0xFF || (b[i + 1] & 0xFF) != 0xDA) {
                    continue;
                }
                int length = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                int components = b[i + 4] & 0xFF;
                if (components >= 1 && components <= 4 && length == 6 + 2 * components) {
                    scans++;
                }
            }
            return scans;
        }

        /** APP1 and APP2 markers. Metadata can hold a few by chance: about 320 in 10 MB of random bytes. */
        static int metadataSegments(byte[] b) {
            int segments = 0;
            for (int i = 2; i + 1 < b.length; i++) {
                int marker = b[i + 1] & 0xFF;
                if ((b[i] & 0xFF) == 0xFF && (marker == 0xE1 || marker == 0xE2)) {
                    segments++;
                }
            }
            return segments;
        }
    }

    /** Reads the EXIF orientation of a JPEG and turns the image upright. Phones save most photos this way. */
    static final class ExifOrientation {

        private ExifOrientation() {
        }

        /** 1 (upright) when there is no EXIF orientation or it can't be read. */
        static int read(byte[] jpeg) {
            try {
                int i = 2;
                while (i + 4 <= jpeg.length && (jpeg[i] & 0xFF) == 0xFF) {
                    int marker = jpeg[i + 1] & 0xFF;
                    int length = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
                    if (marker == 0xDA || length < 2) {
                        return 1; // image data starts: no EXIF before it
                    }
                    int start = i + 4;
                    if (marker == 0xE1 && start + 6 <= jpeg.length && jpeg[start] == 'E' && jpeg[start + 1] == 'x'
                            && jpeg[start + 2] == 'i' && jpeg[start + 3] == 'f') {
                        return fromTiff(jpeg, start + 6, i + 2 + length);
                    }
                    i += 2 + length;
                }
            } catch (IndexOutOfBoundsException e) {
                // a broken segment: treat the photo as upright
            }
            return 1;
        }

        private static int fromTiff(byte[] b, int tiff, int end) {
            boolean little = b[tiff] == 'I' && b[tiff + 1] == 'I';
            int ifd = tiff + u32(b, tiff + 4, little);
            int entries = u16(b, ifd, little);
            for (int n = 0; n < entries; n++) {
                int entry = ifd + 2 + n * 12;
                if (entry + 12 > end) {
                    return 1;
                }
                if (u16(b, entry, little) == 0x0112) {
                    int value = u16(b, entry + 8, little);
                    return value >= 1 && value <= 8 ? value : 1;
                }
            }
            return 1;
        }

        private static int u16(byte[] b, int at, boolean little) {
            int x = b[at] & 0xFF;
            int y = b[at + 1] & 0xFF;
            return little ? (y << 8) | x : (x << 8) | y;
        }

        private static int u32(byte[] b, int at, boolean little) {
            int hi = u16(b, little ? at + 2 : at, little);
            int lo = u16(b, little ? at : at + 2, little);
            return (hi << 16) | lo;
        }

        static BufferedImage apply(BufferedImage image, int orientation) {
            if (orientation <= 1 || orientation > 8) {
                return image;
            }
            int w = image.getWidth();
            int h = image.getHeight();
            boolean swap = orientation >= 5;
            AffineTransform t = new AffineTransform();
            switch (orientation) {
                case 2 -> { t.translate(w, 0); t.scale(-1, 1); }
                case 3 -> { t.translate(w, h); t.rotate(Math.PI); }
                case 4 -> { t.translate(0, h); t.scale(1, -1); }
                case 5 -> { t.rotate(-Math.PI / 2); t.scale(-1, 1); }
                case 6 -> { t.translate(h, 0); t.rotate(Math.PI / 2); }
                case 7 -> { t.scale(-1, 1); t.translate(-h, 0); t.translate(0, w); t.rotate(3 * Math.PI / 2); }
                case 8 -> { t.translate(0, w); t.rotate(3 * Math.PI / 2); }
                default -> { }
            }
            BufferedImage target = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = target.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, target.getWidth(), target.getHeight());
                g.drawImage(image, t, null);
            } finally {
                g.dispose();
            }
            return target;
        }
    }
}
