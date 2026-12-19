package com.roomscanner.pp.room.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.room.web.RoomServiceException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.zip.CRC32;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class ImageProcessorTest {

    private final ImageProcessor processor = processor(2, Duration.ofSeconds(3));

    private static ImageProcessor processor(int maxConcurrent, Duration busyWait) {
        return new ImageProcessor(new RoomImageProperties("http://storage", "key", "secret", "room-images",
                "http://storage/room-images", DataSize.ofMegabytes(10), 10, 1600, 400, 0.8f, maxConcurrent, busyWait));
    }

    @Test
    void aLargeJpegBecomesA1600pxWebpAndA400pxThumbnail() throws IOException {
        ImageProcessor.Processed out = processor.process(encode(picture(3200, 2000), "jpg"));

        assertWebp(out.image(), 1600, 1000);
        assertWebp(out.thumb(), 400, 250);
    }

    @Test
    void aSmallPngIsNotEnlarged() throws IOException {
        ImageProcessor.Processed out = processor.process(encode(picture(300, 200), "png"));

        assertWebp(out.image(), 300, 200);
        assertWebp(out.thumb(), 300, 200);
    }

    @Test
    void aWebpUploadIsRead() throws IOException {
        byte[] webp = processor.process(encode(picture(800, 600), "png")).image().bytes();

        assertWebp(processor.process(webp).image(), 800, 600);
    }

    @Test
    void aPhoneJpegTurnedByExifIsStoredUprightAndWithoutTheExif() throws IOException {
        byte[] jpeg = withExifOrientation(encode(picture(400, 300), "jpg"), 6); // 6 = turn 90° clockwise
        assertThat(ImageProcessor.ExifOrientation.read(jpeg)).isEqualTo(6);

        ImageProcessor.Processed out = processor.process(jpeg);

        assertWebp(out.image(), 300, 400);
        assertThat(new String(out.image().bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("Exif", "EXIF");
    }

    @Test
    void theTypeIsCheckedByContentNotName() {
        byte[] text = "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> processor.process(text))
                .isInstanceOf(RoomServiceException.class)
                .hasMessage("Use a JPEG, PNG or WebP image");
    }

    @Test
    void aBrokenImageIsRefused() {
        byte[] broken = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01, 0x02};

        assertThatThrownBy(() -> processor.process(broken))
                .isInstanceOf(RoomServiceException.class)
                .hasMessageStartingWith("The image could not be read");
    }

    @Test
    void anImageOver50MegapixelsIsRefusedBeforeItIsDecoded() {
        byte[] header = pngHeader(10_000, 6_000); // 60 MP; only the header exists, so a full decode would fail

        assertThatThrownBy(() -> processor.process(header))
                .isInstanceOf(RoomServiceException.class)
                .hasMessage("The image is too large: use one under 50 megapixels");
    }

    @Test
    void aWideJpegIsDecodedAtAboutTwiceTheStoredWidth() throws IOException {
        byte[] jpeg = encode(picture(6400, 400), "jpg");

        BufferedImage decoded = processor.decode(jpeg, ImageProcessor.ImageType.JPEG, 1);

        assertThat(decoded.getWidth()).isEqualTo(3200);
        assertThat(decoded.getHeight()).isEqualTo(200);
        assertWebp(processor.process(jpeg).image(), 1600, 100);
    }

    @Test
    void aWideWebpIsScaledWhileDecoding() throws IOException {
        byte[] webp = encodeWebp(picture(6400, 400));

        BufferedImage decoded = processor.decode(webp, ImageProcessor.ImageType.WEBP, 1);

        assertThat(decoded.getWidth()).isEqualTo(3200);
        assertThat(decoded.getHeight()).isEqualTo(200);
    }

    @Test
    void aTallImageIsDecodedWithinTheMemoryBudget() throws IOException {
        byte[] png = encode(picture(1000, 12_000), "png"); // 12 MP, narrower than the stored width

        BufferedImage decoded = processor.decode(png, ImageProcessor.ImageType.PNG, 1);

        assertThat((long) decoded.getWidth() * decoded.getHeight()).isLessThanOrEqualTo(
                ImageProcessor.DECODE_BUDGET_PIXELS);
        assertThat(decoded.getWidth()).isEqualTo(500);
    }

    @Test
    void theSampleStepUsesTheUprightWidth() {
        assertThat(processor.sampleStep(1000, 9800, 1)).isEqualTo(2); // the budget decides
        assertThat(processor.sampleStep(1000, 9800, 6)).isEqualTo(3); // turned: 9800 wide, about 2 x 1600
        assertThat(processor.sampleStep(1600, 1200, 1)).isEqualTo(1);
    }

    @Test
    void whenEveryProcessingSlotIsTakenTheUploadIsBusy() throws Exception {
        ImageProcessor single = processor(1, Duration.ZERO);
        byte[] png = encode(picture(40, 30), "png");
        single.permits.acquire();
        try {
            assertThatThrownBy(() -> single.process(png)).isInstanceOf(ImageProcessingBusyException.class);
        } finally {
            single.permits.release();
        }
        assertWebp(single.process(png).image(), 40, 30);
    }

    @Test
    void aRefusedImageGivesItsSlotBack() throws IOException {
        ImageProcessor single = processor(1, Duration.ZERO);
        byte[] broken = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01, 0x02};
        assertThatThrownBy(() -> single.process(broken)).isInstanceOf(RoomServiceException.class);

        assertWebp(single.process(encode(picture(40, 30), "png")).image(), 40, 30);
    }

    private static void assertWebp(ImageProcessor.Output output, int width, int height) throws IOException {
        byte[] b = output.bytes();
        assertThat(new String(b, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(b, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        // The simple lossy format: one "VP8 " chunk and nothing else, so no EXIF, XMP or ICC chunk (those need VP8X).
        assertThat(new String(b, 12, 4, StandardCharsets.US_ASCII)).isEqualTo("VP8 ");
        int chunkSize = ByteBuffer.wrap(b, 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertThat(b.length).isEqualTo(20 + chunkSize + (chunkSize % 2));
        assertThat(output.width()).isEqualTo(width);
        assertThat(output.height()).isEqualTo(height);
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(b));
        assertThat(read.getWidth()).isEqualTo(width);
        assertThat(read.getHeight()).isEqualTo(height);
    }

    static BufferedImage picture(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x5f9fd8));
        g.fillRect(0, 0, width, height);
        g.setColor(new Color(0xc7a96a));
        g.fillRect(0, 0, width / 2, height / 3);
        g.dispose();
        return image;
    }

    static byte[] encode(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    static byte[] encodeWebp(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByMIMEType("image/webp").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), writer.getDefaultWriteParam());
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** A PNG signature and IHDR chunk only: enough for a reader to report the size. */
    static byte[] pngHeader(int width, int height) {
        ByteBuffer ihdr = ByteBuffer.allocate(17);
        ihdr.put("IHDR".getBytes(StandardCharsets.US_ASCII)).putInt(width).putInt(height)
                .put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        CRC32 crc = new CRC32();
        crc.update(ihdr.array());
        return ByteBuffer.allocate(8 + 4 + 17 + 4)
                .put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})
                .putInt(13).put(ihdr.array()).putInt((int) crc.getValue())
                .array();
    }

    /** Puts an APP1 EXIF segment with only an orientation tag right after the JPEG's start marker. */
    static byte[] withExifOrientation(byte[] jpeg, int orientation) {
        byte[] tiff = {
                'M', 'M', 0, 42, 0, 0, 0, 8,         // big-endian TIFF, first IFD at 8
                0, 1,                                // one entry
                0x01, 0x12, 0, 3, 0, 0, 0, 1,        // orientation, SHORT, count 1
                0, (byte) orientation, 0, 0,         // value
                0, 0, 0, 0};                         // no next IFD
        byte[] header = {'E', 'x', 'i', 'f', 0, 0};
        int length = 2 + header.length + tiff.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        out.write(length >> 8);
        out.write(length & 0xFF);
        out.writeBytes(header);
        out.writeBytes(tiff);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }
}
