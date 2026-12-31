package com.roomscanner.pp.room.image;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/** JPEGs for the tests of the scan and metadata limits (M2-73), as in Account Service's {@code ProfileLogoTest}. */
public final class CraftedJpegs {

    private static final byte[] SOI = {(byte) 0xFF, (byte) 0xD8};
    private static final byte[] EOI = {(byte) 0xFF, (byte) 0xD9};

    private CraftedJpegs() {
    }

    public static byte[] progressive(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /** The last scan (its header up to the end marker) {@code extra} more times: a tiny file, but slow to decode. */
    public static byte[] repeatLastScan(byte[] jpeg, int extra) {
        int end = jpeg.length - EOI.length;
        byte[] scan = Arrays.copyOfRange(jpeg, lastScan(jpeg), end);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, end);
        for (int n = 0; n < extra; n++) {
            out.writeBytes(scan);
        }
        out.writeBytes(EOI);
        return out.toByteArray();
    }

    /** {@code count} empty segments of type {@code marker} (4 bytes each) right after the start marker. */
    public static byte[] withEmptySegments(byte[] jpeg, int marker, int count) {
        ByteArrayOutputStream segments = new ByteArrayOutputStream();
        for (int n = 0; n < count; n++) {
            segments.writeBytes(new byte[] {(byte) 0xFF, (byte) marker, 0, 2});
        }
        return afterStart(jpeg, segments.toByteArray());
    }

    /** A comment segment of length 0, which is not valid: the decoder skips it and reads on. */
    static byte[] withZeroLengthComment(byte[] jpeg) {
        return afterStart(jpeg, new byte[] {(byte) 0xFF, (byte) 0xFE, 0, 0});
    }

    /**
     * A restart interval, the last scan's header, then an {@code FF 02} "segment" that holds the header {@code extra}
     * more times. The decoder drops {@code FF 02} and reads the headers.
     */
    static byte[] scansInAFakeSegment(byte[] jpeg, int extra) {
        int scan = lastScan(jpeg);
        byte[] header = Arrays.copyOfRange(jpeg, scan, scan + 2 + length(jpeg, scan));
        int fake = 2 + extra * header.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, scan);
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xDD, 0, 4, 0, 8});
        out.writeBytes(header);
        out.writeBytes(new byte[] {(byte) 0xFF, 2, (byte) (fake >> 8), (byte) fake});
        for (int n = 0; n < extra; n++) {
            out.writeBytes(header);
        }
        out.writeBytes(EOI);
        return out.toByteArray();
    }

    /** A JPEG with only the image's tables and an end marker, then the whole image. The decoder reads both. */
    static byte[] behindATablesOnlyJpeg(byte[] jpeg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(SOI);
        for (int i = 2; (jpeg[i + 1] & 0xFF) != 0xDA; i += 2 + length(jpeg, i)) {
            int marker = jpeg[i + 1] & 0xFF;
            if (marker == 0xDB || marker == 0xC4) { // quantization and Huffman tables
                out.write(jpeg, i, 2 + length(jpeg, i));
            }
        }
        out.writeBytes(EOI);
        out.writeBytes(jpeg);
        return out.toByteArray();
    }

    /** {@code bytes} of random data, the same on every run, in APP15 segments right after the start marker. */
    static byte[] withRandomMetadata(byte[] jpeg, int bytes) {
        Random random = new Random(297);
        ByteArrayOutputStream segments = new ByteArrayOutputStream();
        for (int left = bytes; left > 0; ) {
            byte[] data = new byte[Math.min(left, 65_533)];
            random.nextBytes(data);
            int length = data.length + 2;
            segments.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xEF, (byte) (length >> 8), (byte) length});
            segments.writeBytes(data);
            left -= data.length;
        }
        return afterStart(jpeg, segments.toByteArray());
    }

    static int pairs(byte[] bytes, int first, int second) {
        int count = 0;
        for (int i = 0; i + 1 < bytes.length; i++) {
            if ((bytes[i] & 0xFF) == first && (bytes[i + 1] & 0xFF) == second) {
                count++;
            }
        }
        return count;
    }

    private static byte[] afterStart(byte[] jpeg, byte[] segments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(SOI);
        out.writeBytes(segments);
        out.write(jpeg, SOI.length, jpeg.length - SOI.length);
        return out.toByteArray();
    }

    private static int lastScan(byte[] jpeg) {
        int scan = -1;
        for (int i = 2; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xDA) {
                scan = i;
            }
        }
        return scan;
    }

    private static int length(byte[] jpeg, int marker) {
        return ((jpeg[marker + 2] & 0xFF) << 8) | (jpeg[marker + 3] & 0xFF);
    }
}
