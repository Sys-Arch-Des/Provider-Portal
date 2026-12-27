package com.roomscanner.pp.account;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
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

import com.luciad.imageio.webp.WebPReadParam;

import org.springframework.stereotype.Component;

import com.roomscanner.pp.account.ProfileService.ProfileFailure;

/**
 * Turns an uploaded logo into what is stored (M2-28d, PP-PROFILE-M01). The type is checked by the file's first bytes, a
 * JPEG is turned upright from its EXIF orientation, and the image is drawn again into a new one, so no metadata (EXIF,
 * GPS, ICC) is kept. The result is a lossy WebP that fits in {@value #MAX_SIDE} x {@value #MAX_SIDE}: the logo keeps its
 * proportions and transparency, is never cropped, and a smaller one is not enlarged.
 *
 * <p>Adapted from room-service's {@code ImageProcessor}. Memory: a 5 MB file can hold a 50-megapixel image, so it is
 * decoded already shrunk to about four times the stored size, and at most {@value #MAX_CONCURRENT} uploads are processed
 * at once. The next waits {@link #BUSY_WAIT}, then gets a retryable 503.
 *
 * <p>Time: the pixel limit does not limit decoding time. A progressive JPEG can repeat a tiny scan many times, and the
 * decoder goes over the whole image for each one, so a JPEG with more than {@value #MAX_JPEG_SCANS} scans is refused
 * before decoding. A normal progressive JPEG has about 10. The same goes for a JPEG with more than
 * {@value #MAX_JPEG_METADATA_SEGMENTS} APP1 or APP2 segments. Both checks run before a processing slot is taken.
 */
@Component
class LogoImages {
    static final int MAX_SIDE = 256;
    static final long MAX_UPLOAD_BYTES = 5L * 1024 * 1024;
    /** Refuses images that would take too much memory to decode, for example a crafted 50000 x 50000 PNG. */
    static final long MAX_PIXELS = 50_000_000L;
    /** Refuses a JPEG crafted to keep the decoder busy (see the class comment). */
    static final int MAX_JPEG_SCANS = 20;
    /**
     * Refuses a JPEG with many APP1 or APP2 segments. The JDK decoder keeps each in a list and goes over the whole list
     * for every new one, so the time grows with the square of their number, before any pixel is read. An empty one is
     * only 4 bytes. 1,000 decode in about 14 ms; ordinary photos have about 10.
     */
    static final int MAX_JPEG_METADATA_SEGMENTS = 1_000;
    private static final long DECODE_BUDGET_PIXELS = 4_000_000L;
    private static final int MAX_CONCURRENT = 2;
    private static final Duration BUSY_WAIT = Duration.ofSeconds(3);
    private static final float QUALITY = 0.85f;

    /** Package-private so tests can take the permits and see the busy answer. */
    final Semaphore permits = new Semaphore(MAX_CONCURRENT, true);

    LogoImages() {
        ImageIO.setUseCache(false); // work in memory, no temporary files
    }

    record Encoded(byte[] bytes, int width, int height) {}

    Encoded process(byte[] upload) {
        if (upload.length > MAX_UPLOAD_BYTES) throw ProfileFailure.imageTooLarge();
        ImageType type = ImageType.sniff(upload);
        if (type == null) throw ProfileFailure.unsupportedImage();
        if (type == ImageType.JPEG && JpegScans.count(upload, MAX_JPEG_SCANS) > MAX_JPEG_SCANS) {
            throw ProfileFailure.tooManyJpegScans();
        }
        if (type == ImageType.JPEG && JpegScans.metadataSegments(upload) > MAX_JPEG_METADATA_SEGMENTS) {
            throw ProfileFailure.tooManyJpegSegments();
        }
        if (type == ImageType.WEBP && ImageType.isAnimatedWebp(upload)) throw ProfileFailure.animatedImage();
        acquire();
        try {
            int orientation = type == ImageType.JPEG ? ExifOrientation.read(upload) : 1;
            BufferedImage upright = ExifOrientation.apply(decode(upload, type, orientation), orientation);
            return encode(fit(upright, MAX_SIDE));
        } finally {
            permits.release();
        }
    }

    private void acquire() {
        try {
            if (!permits.tryAcquire(BUSY_WAIT.toMillis(), TimeUnit.MILLISECONDS)) throw ProfileFailure.logoBusy();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ProfileFailure.logoBusy();
        }
    }

    /**
     * Every n-th pixel in each direction is read, so the decoded image is about four times the stored size. With only
     * twice, thin lines in a large logo came out as dashes. {@link #DECODE_BUDGET_PIXELS} still caps the memory.
     */
    private static int sampleStep(int width, int height) {
        int forSize = Math.max(1, Math.max(width, height) / (4 * MAX_SIDE));
        int forBudget = (int) Math.ceil(Math.sqrt((double) width * height / DECODE_BUDGET_PIXELS));
        return Math.max(forSize, Math.max(1, forBudget));
    }

    private static BufferedImage decode(byte[] upload, ImageType type, int orientation) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw ProfileFailure.unreadableImage();
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * height > MAX_PIXELS) throw ProfileFailure.imageTooManyPixels();
                int step = sampleStep(width, height);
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
        } catch (ProfileFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException e) {
            throw ProfileFailure.unreadableImage();
        }
    }

    /** Scales to fit in {@code side} x {@code side}, keeping the proportions and any transparency. */
    static BufferedImage fit(BufferedImage source, int side) {
        double scale = Math.min(1.0, Math.min((double) side / source.getWidth(), (double) side / source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        boolean alpha = source.getColorModel().hasAlpha();
        BufferedImage current = source;
        // Halve in steps first: one big bilinear step skips pixels and looks rough.
        while (current.getWidth() / 2 >= width && current.getHeight() / 2 >= height) {
            current = draw(current, current.getWidth() / 2, current.getHeight() / 2, alpha);
        }
        return draw(current, width, height, alpha);
    }

    /** A new image of a plain type: drops metadata and unusual colour models. */
    private static BufferedImage draw(BufferedImage source, int width, int height, boolean alpha) {
        BufferedImage target = new BufferedImage(width, height,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            if (!alpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, width, height);
            }
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private static Encoded encode(BufferedImage image) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByMIMEType("image/webp");
        if (!writers.hasNext()) throw new IllegalStateException("No WebP encoder: webp-imageio is missing");
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionType("Lossy");
            param.setCompressionQuality(QUALITY);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode WebP", e);
        } finally {
            writer.dispose();
        }
        return new Encoded(bytes.toByteArray(), image.getWidth(), image.getHeight());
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

        /** A WebP with the animation flag in its VP8X header. Only the first frame would be read, so it is refused. */
        static boolean isAnimatedWebp(byte[] b) {
            return b.length >= 21 && b[12] == 'V' && b[13] == 'P' && b[14] == '8' && b[15] == 'X' && (b[20] & 0x02) != 0;
        }
    }

    /** Counts the parts of a JPEG that make the decoder slow, without decoding anything. */
    static final class JpegScans {
        private JpegScans() {}

        /**
         * Counts every scan header at every position of the file, and stops once {@code limit} is passed. It does not
         * walk the segments by their lengths: the decoder reads on past markers that such a walk would trust (a fake
         * segment, a length below 2, an early EOI after a tables-only JPEG), so scans could be decoded but not counted.
         * A scan can only start at {@code FF DA} with a length of {@code 6 + 2n} and {@code n} components, 1 to 4; the
         * decoder refuses any other. Checking both keeps {@code FF DA} that occurs by chance in other data from counting.
         */
        static int count(byte[] b, int limit) {
            int scans = 0;
            for (int i = 2; i + 4 < b.length && scans <= limit; i++) {
                if ((b[i] & 0xFF) != 0xFF || (b[i + 1] & 0xFF) != 0xDA) continue;
                int length = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                int components = b[i + 4] & 0xFF;
                if (components >= 1 && components <= 4 && length == 6 + 2 * components) scans++;
            }
            return scans;
        }

        /**
         * Counts every APP1 and APP2 marker at every position, as {@link #count} does for scans, so no segment
         * length can hide one. Random bytes give a few by chance: 5 MB of them gave at most 193.
         */
        static int metadataSegments(byte[] b) {
            int segments = 0;
            for (int i = 2; i + 1 < b.length; i++) {
                int marker = b[i + 1] & 0xFF;
                if ((b[i] & 0xFF) == 0xFF && (marker == 0xE1 || marker == 0xE2)) segments++;
            }
            return segments;
        }
    }

    /** Reads the EXIF orientation of a JPEG and turns the image upright. Phones save most photos this way. */
    static final class ExifOrientation {
        private ExifOrientation() {}

        /** 1 (upright) when there is no EXIF orientation or it can't be read. */
        static int read(byte[] jpeg) {
            try {
                int i = 2;
                while (i + 4 <= jpeg.length && (jpeg[i] & 0xFF) == 0xFF) {
                    int marker = jpeg[i + 1] & 0xFF;
                    int length = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
                    if (marker == 0xDA || length < 2) return 1; // image data starts: no EXIF before it
                    int start = i + 4;
                    if (marker == 0xE1 && start + 6 <= jpeg.length && jpeg[start] == 'E' && jpeg[start + 1] == 'x'
                            && jpeg[start + 2] == 'i' && jpeg[start + 3] == 'f') {
                        return fromTiff(jpeg, start + 6, i + 2 + length);
                    }
                    i += 2 + length;
                }
            } catch (IndexOutOfBoundsException e) {
                // a broken segment: treat the image as upright
            }
            return 1;
        }

        private static int fromTiff(byte[] b, int tiff, int end) {
            boolean little = b[tiff] == 'I' && b[tiff + 1] == 'I';
            int ifd = tiff + u32(b, tiff + 4, little);
            int entries = u16(b, ifd, little);
            for (int n = 0; n < entries; n++) {
                int entry = ifd + 2 + n * 12;
                if (entry + 12 > end) return 1;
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

        /** A JPEG has no transparency, so the turned image is plain RGB. */
        static BufferedImage apply(BufferedImage image, int orientation) {
            if (orientation <= 1 || orientation > 8) return image;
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
