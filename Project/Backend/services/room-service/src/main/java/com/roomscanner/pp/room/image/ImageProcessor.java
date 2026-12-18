package com.roomscanner.pp.room.image;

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
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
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
 */
@Component
public class ImageProcessor {

    /** Refuses images that would take too much memory to decode, for example a crafted 50000 x 50000 PNG. */
    static final long MAX_PIXELS = 50_000_000L;

    private final RoomImageProperties properties;

    public ImageProcessor(RoomImageProperties properties) {
        this.properties = properties;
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
        BufferedImage decoded = decode(upload);
        BufferedImage upright = type == ImageType.JPEG ? ExifOrientation.apply(decoded, ExifOrientation.read(upload))
                : decoded;
        BufferedImage image = scaleToWidth(upright, properties.width());
        BufferedImage thumb = scaleToWidth(image, properties.thumbWidth());
        return new Processed(encode(image), encode(thumb));
    }

    private static BufferedImage decode(byte[] upload) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw unreadable();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > MAX_PIXELS) {
                    throw RoomServiceException.invalid("The image is too large: use one under 50 megapixels");
                }
                return reader.read(0);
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
