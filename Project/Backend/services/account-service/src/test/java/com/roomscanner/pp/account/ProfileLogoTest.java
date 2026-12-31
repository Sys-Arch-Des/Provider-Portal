package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.zip.CRC32;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-28d: the logo upload. The databases are disposable containers, so every stored logo is temporary. Images are drawn
 * in the test, so the expected sizes and pixels are known.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Testcontainers
class ProfileLogoTest {
    private static final String UPLOAD = "/api/v1/providers/me/logo";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired LogoImages images;
    @Autowired @Qualifier("directoryDataSource") DataSource directory;
    @Autowired @Qualifier("shard1DataSource") DataSource shard1;
    @Autowired @Qualifier("shard2DataSource") DataSource shard2;
    @MockitoBean JavaMailSender mail;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        Map.of("directory", "account_directory", "shard1", "account_shard_1", "shard2", "account_shard_2")
                .forEach((setting, name) -> {
                    String prefix = "account.database." + setting;
                    registry.add(prefix + ".url", () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":"
                            + POSTGRES.getMappedPort(5432) + "/" + name);
                    registry.add(prefix + ".username", POSTGRES::getUsername);
                    registry.add(prefix + ".password", POSTGRES::getPassword);
                });
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void resizesAWideLogoToFitAndKeepsItsTransparency() throws IOException {
        UUID id = seed("SERVING", "+84901000701");
        // 1200 x 600: the left half is transparent, the right half solid blue.
        BufferedImage wide = new BufferedImage(1200, 600, BufferedImage.TYPE_INT_ARGB);
        fill(wide, 600, 0, 600, 600, Color.BLUE);

        var response = upload(id.toString(), png(wide), "logo.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode logo = response.getBody();
        assertThat(logo.path("width").asInt()).isEqualTo(256);
        assertThat(logo.path("height").asInt()).isEqualTo(128);
        String url = logo.path("url").asText();
        assertThat(url).matches("/api/v1/providers/" + id + "/logo/[0-9a-f-]{36}\\.webp");

        var served = rest.getForEntity(url, byte[].class);
        assertThat(served.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(served.getHeaders().getContentType()).hasToString("image/webp");
        assertThat(served.getHeaders().getCacheControl()).contains("public", "immutable");
        assertThat(served.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(logo.path("sizeBytes").asLong()).isEqualTo(served.getBody().length);

        BufferedImage stored = ImageIO.read(new ByteArrayInputStream(served.getBody()));
        assertThat(stored.getWidth()).isEqualTo(256);
        assertThat(stored.getHeight()).isEqualTo(128);
        assertThat(alpha(stored, 32, 64)).isLessThan(16);
        assertThat(alpha(stored, 224, 64)).isGreaterThan(240);
        Color right = new Color(stored.getRGB(224, 64), true);
        assertThat(right.getBlue()).isGreaterThan(200);
        assertThat(right.getRed()).isLessThan(40);

        assertThat(profile(id).path("logo")).isEqualTo(logo);
    }

    @Test
    void fitsATallLogoAndNeverEnlargesASmallOne() throws IOException {
        UUID id = seed("SERVING", "+84901000702");

        var tall = upload(id.toString(), jpeg(solid(300, 900, Color.RED)), "tall.jpg");
        assertThat(tall.getBody().path("width").asInt()).isEqualTo(85);
        assertThat(tall.getBody().path("height").asInt()).isEqualTo(256);

        var small = upload(id.toString(), jpeg(solid(100, 80, Color.GREEN)), "small.jpg");
        assertThat(small.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(small.getBody().path("width").asInt()).isEqualTo(100);
        assertThat(small.getBody().path("height").asInt()).isEqualTo(80);
        BufferedImage stored = ImageIO.read(new ByteArrayInputStream(
                rest.getForEntity(small.getBody().path("url").asText(), byte[].class).getBody()));
        assertThat(stored.getWidth()).isEqualTo(100);
        assertThat(stored.getHeight()).isEqualTo(80);
    }

    @Test
    void acceptsAWebpLogo() throws IOException {
        UUID id = seed("SERVING", "+84901000703");
        var first = upload(id.toString(), png(solid(600, 600, Color.ORANGE)), "logo.png");
        byte[] webp = rest.getForEntity(first.getBody().path("url").asText(), byte[].class).getBody();

        var again = upload(id.toString(), webp, "logo.webp");

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().path("width").asInt()).isEqualTo(256);
    }

    @Test
    void refusesFilesThatAreNotImagesAndKeepsTheCurrentLogo() throws IOException {
        UUID id = seed("SERVING", "+84901000704");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();

        // Named and sent as a PNG, but the content is text: the type comes from the first bytes.
        var text = upload(id.toString(), "not an image".getBytes(StandardCharsets.UTF_8), "logo.png");
        assertThat(text.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(code(text)).isEqualTo("UNSUPPORTED_IMAGE_TYPE");

        // A PNG signature followed by garbage.
        byte[] broken = Arrays.copyOf(png(solid(400, 400, Color.RED)), 60);
        var corrupt = upload(id.toString(), broken, "broken.png");
        assertThat(corrupt.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(corrupt)).isEqualTo("IMAGE_UNREADABLE");

        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAHugeImageBeforeDecodingIt() throws IOException {
        UUID id = seed("SERVING", "+84901000705");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();

        var huge = upload(id.toString(), pngHeader(60_000, 60_000), "huge.png");

        assertThat(huge.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(huge.getBody().at("/error/message").asText()).contains("50 megapixels");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAFileOverFiveMegabytes() throws IOException {
        UUID id = seed("SERVING", "+84901000706");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] large = Arrays.copyOf(png(solid(10, 10, Color.RED)), 5 * 1024 * 1024 + 1);

        var refused = upload(id.toString(), large, "large.png");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(code(refused)).isEqualTo("IMAGE_TOO_LARGE");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAFileOverTheMultipartLimitWithTheSameError() throws IOException, InterruptedException {
        UUID id = seed("SERVING", "+84901000714");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        // Over spring.servlet.multipart.max-file-size (6 MB): refused before any controller runs.
        byte[] huge = Arrays.copyOf(png(solid(10, 10, Color.RED)), 6 * 1024 * 1024 + 512 * 1024);

        // A complete request with a Content-Length, as Nginx sends it after buffering the body. Tomcat closes the
        // connection after a 413, so a client still streaming the body (RestTemplate here) may lose the answer.
        String boundary = "logo-" + UUID.randomUUID();
        var body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"huge.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        body.writeBytes(huge);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        var request = HttpRequest.newBuilder(URI.create(rest.getRootUri() + UPLOAD))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(ProfileController.PROVIDER_HEADER, id.toString())
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        HttpResponse<String> refused;
        try (var client = HttpClient.newHttpClient()) {
            refused = client.send(request, HttpResponse.BodyHandlers.ofString());
        }

        assertThat(refused.statusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE.value());
        assertThat(refused.body()).contains("\"code\":\"IMAGE_TOO_LARGE\"");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAMultipartBodyWithoutABoundary() {
        UUID id = seed("SERVING", "+84901000715");
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_TYPE, "multipart/form-data");
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());

        var refused = rest.exchange(UPLOAD, HttpMethod.PUT, new HttpEntity<>("not multipart", headers), JsonNode.class);

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(refused)).isEqualTo("VALIDATION_ERROR");
        assertThat(refused.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("file");
    }

    @Test
    void refusesAJpegWithTooManyScansBeforeDecodingIt() throws IOException {
        UUID id = seed("SERVING", "+84901000716");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] crafted = repeatLastScan(jpeg(solid(400, 400, Color.RED)), LogoImages.MAX_JPEG_SCANS);
        assertThat(LogoImages.JpegScans.count(crafted, 100)).isEqualTo(LogoImages.MAX_JPEG_SCANS + 1);

        var refused = upload(id.toString(), crafted, "crafted.jpg");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertThat(refused.getBody().at("/error/message").asText()).contains("too many scans");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAJpegWhoseSegmentLengthIsTooShortToCountItsScans() throws IOException {
        UUID id = seed("SERVING", "+84901000720");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        // A comment segment of length 0 right after SOI: the JDK decoder skips it and decodes every scan after it.
        byte[] tooMany = repeatLastScan(progressiveJpeg(solid(600, 400, Color.RED)), LogoImages.MAX_JPEG_SCANS);
        byte[] crafted = new byte[tooMany.length + 4];
        System.arraycopy(tooMany, 0, crafted, 0, 2);
        crafted[2] = (byte) 0xFF;
        crafted[3] = (byte) 0xFE;
        System.arraycopy(tooMany, 2, crafted, 6, tooMany.length - 2);
        // The file decodes, so only the scan check can refuse it.
        assertThat(ImageIO.read(new ByteArrayInputStream(crafted))).isNotNull();

        var refused = upload(id.toString(), crafted, "crafted.jpg");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAJpegWhoseExtraScansSitInsideAFakeSegment() throws IOException {
        UUID id = seed("SERVING", "+84901000721");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] crafted = scansInAFakeSegment(progressiveJpeg(solid(600, 400, Color.RED)), 30);
        // The file decodes, so only the scan check can refuse it.
        assertThat(ImageIO.read(new ByteArrayInputStream(crafted))).isNotNull();

        var refused = upload(id.toString(), crafted, "crafted.jpg");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesAJpegWithTooManyScansBehindATablesOnlyJpeg() throws IOException {
        UUID id = seed("SERVING", "+84901000722");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] progressive = progressiveJpeg(solid(600, 400, Color.RED));
        byte[] crafted = concat(tablesOnly(progressive), repeatLastScan(progressive, LogoImages.MAX_JPEG_SCANS));
        // The file decodes, so only the scan check can refuse it.
        assertThat(ImageIO.read(new ByteArrayInputStream(crafted))).isNotNull();

        var refused = upload(id.toString(), crafted, "crafted.jpg");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertCurrentLogo(id, current);
    }

    @Test
    void acceptsAJpegWhoseMetadataHoldsScanMarkersByChance() throws IOException {
        UUID id = seed("SERVING", "+84901000723");
        byte[] jpeg = withRandomMetadata(progressiveJpeg(solid(600, 400, Color.GREEN)), 2 * 1024 * 1024);
        // More FF DA pairs than the limit, but only the image's own are scan headers the decoder would read.
        assertThat(pairs(jpeg, 0xFF, 0xDA)).isGreaterThan(LogoImages.MAX_JPEG_SCANS);
        assertThat(LogoImages.JpegScans.count(jpeg, 100)).isBetween(2, LogoImages.MAX_JPEG_SCANS);

        var uploaded = upload(id.toString(), jpeg, "metadata.jpg");

        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void refusesAJpegWithThousandsOfEmptyMetadataSegments() throws IOException {
        UUID id = seed("SERVING", "+84901000724");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] crafted = withEmptySegments(progressiveJpeg(solid(600, 400, Color.RED)), 0xE2, 5_000);
        // The file decodes, so only the segment check can refuse it.
        assertThat(ImageIO.read(new ByteArrayInputStream(crafted))).isNotNull();

        var refused = upload(id.toString(), crafted, "crafted.jpg");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertThat(refused.getBody().at("/error/message").asText()).contains("metadata");
        assertCurrentLogo(id, current);
    }

    @Test
    void refusesACraftedJpegBeforeItNeedsAProcessingSlot() throws IOException {
        UUID id = seed("SERVING", "+84901000725");
        byte[] progressive = progressiveJpeg(solid(600, 400, Color.RED));
        int taken = images.permits.drainPermits();
        try {
            for (byte[] crafted : List.of(repeatLastScan(progressive, LogoImages.MAX_JPEG_SCANS),
                    withEmptySegments(progressive, 0xE1, LogoImages.MAX_JPEG_METADATA_SEGMENTS + 1))) {
                var refused = upload(id.toString(), crafted, "crafted.jpg");

                // 503 would mean the check waited for a slot first.
                assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
            }
        } finally {
            images.permits.release(taken);
        }
        assertThat(logoRows(id)).isZero();
    }

    @Test
    void acceptsANormalProgressiveJpeg() throws IOException {
        UUID id = seed("SERVING", "+84901000717");
        byte[] progressive = progressiveJpeg(solid(600, 400, Color.GREEN));
        assertThat(LogoImages.JpegScans.count(progressive, 100)).isBetween(2, LogoImages.MAX_JPEG_SCANS);

        var uploaded = upload(id.toString(), progressive, "progressive.jpg");

        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(uploaded.getBody().path("width").asInt()).isEqualTo(256);
    }

    @Test
    void turnsAJpegUprightFromItsExifOrientation() throws IOException {
        UUID id = seed("SERVING", "+84901000718");
        // Stored 400 x 200, left half red, right half blue. Orientation 6: turn 90 degrees clockwise to show it,
        // so it is 200 x 400 upright, red on top and blue below.
        BufferedImage stored = solid(400, 200, Color.RED);
        fill(stored, 200, 0, 200, 200, Color.BLUE);

        var uploaded = upload(id.toString(), withExifOrientation(jpeg(stored), 6), "phone.jpg");

        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(uploaded.getBody().path("width").asInt()).isEqualTo(128);
        assertThat(uploaded.getBody().path("height").asInt()).isEqualTo(256);
        BufferedImage logo = ImageIO.read(new ByteArrayInputStream(
                rest.getForEntity(uploaded.getBody().path("url").asText(), byte[].class).getBody()));
        Color top = new Color(logo.getRGB(64, 64));
        Color bottom = new Color(logo.getRGB(64, 192));
        assertThat(top.getRed()).isGreaterThan(200);
        assertThat(top.getBlue()).isLessThan(60);
        assertThat(bottom.getBlue()).isGreaterThan(200);
        assertThat(bottom.getRed()).isLessThan(60);
    }

    @Test
    void refusesAnAnimatedWebpWithAClearMessage() throws IOException {
        UUID id = seed("SERVING", "+84901000719");

        var refused = upload(id.toString(), animatedWebpHeader(), "animated.webp");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(code(refused)).isEqualTo("IMAGE_UNREADABLE");
        assertThat(refused.getBody().at("/error/message").asText()).contains("Animated images are not supported");
        assertThat(logoRows(id)).isZero();
    }

    @Test
    void aFailedSaveKeepsTheCurrentLogo() throws IOException {
        UUID id = seed("SERVING", "+84901000707");
        JsonNode current = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        var shard = new JdbcTemplate(shard1);
        shard.execute("""
                CREATE FUNCTION fail_logo_update() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'injected failure'; END $$
                """);
        shard.execute("""
                CREATE TRIGGER fail_logo_update BEFORE UPDATE OF logo ON provider_account
                FOR EACH ROW WHEN (NEW.account_id = '%s') EXECUTE FUNCTION fail_logo_update()
                """.formatted(id));
        try {
            var failed = upload(id.toString(), png(solid(400, 400, Color.RED)), "new.png");

            assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(failed.getBody().at("/error/retryable").asBoolean()).isTrue();
            assertCurrentLogo(id, current);
            assertThat(logoRows(id)).isEqualTo(1);
        } finally {
            shard.execute("DROP TRIGGER fail_logo_update ON provider_account");
            shard.execute("DROP FUNCTION fail_logo_update()");
        }
    }

    @Test
    void refusesUploadsWhileTheAccountIsMoving() throws IOException {
        UUID id = seed("FENCED", "+84901000708");

        var refused = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(refused)).isEqualTo("ACCOUNT_MIGRATING");
        assertThat(logoRows(id)).isZero();
    }

    /** The upload read the old shard just before the move ended. */
    @Test
    void anUploadForAnAccountThatHasJustMovedCanBeRepeated() throws IOException {
        UUID id = seed("MOVED", "+84901000748");
        new JdbcTemplate(shard1).update("DELETE FROM provider_account WHERE account_id = ?", id);

        var refused = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(refused)).isEqualTo("ACCOUNT_MIGRATING");
    }

    @Test
    void answersBusyWhenEveryProcessingSlotIsTaken() throws IOException {
        UUID id = seed("SERVING", "+84901000709");
        int taken = images.permits.drainPermits();
        try {
            var busy = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png");

            assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(code(busy)).isEqualTo("TEMPORARILY_UNAVAILABLE");
            assertThat(busy.getBody().at("/error/retryable").asBoolean()).isTrue();
        } finally {
            images.permits.release(taken);
        }
        assertThat(logoRows(id)).isZero();
    }

    @Test
    void needsTheCallerAndAFile() throws IOException {
        UUID id = seed("SERVING", "+84901000710");

        assertThat(upload(null, png(solid(10, 10, Color.BLUE)), "logo.png").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        var noFile = upload(id.toString(), new byte[0], "empty.png");
        assertThat(noFile.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(noFile.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("file");
        assertThat(upload(UUID.randomUUID().toString(), png(solid(10, 10, Color.BLUE)), "logo.png").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void servesOnlyTheCurrentLogoOfThatAccount() throws IOException {
        UUID id = seed("SERVING", "+84901000711");
        UUID other = seed("SERVING", "+84901000712");
        String first = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "a.png").getBody().path("url").asText();
        String second = upload(id.toString(), png(solid(400, 400, Color.RED)), "b.png").getBody().path("url").asText();

        assertThat(rest.getForEntity(second, byte[].class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity(first, byte[].class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.getForEntity(second.replace(id.toString(), other.toString()), byte[].class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.getForEntity("/api/v1/providers/not-a-uuid/logo/x.webp", byte[].class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(logoRows(id)).isEqualTo(1);
        // The logo is its own resource: uploads leave the profile version alone.
        assertThat(profile(id).path("version").asLong()).isEqualTo(1);
    }

    @Test
    void theLogoMovesWithTheAccount() throws IOException {
        UUID id = seed("SERVING", "+84901000713");
        JsonNode logo = upload(id.toString(), png(solid(400, 400, Color.BLUE)), "logo.png").getBody();
        byte[] before = rest.getForEntity(logo.path("url").asText(), byte[].class).getBody();

        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());
        headers.set("If-Match", "1");
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var moved = rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH,
                new HttpEntity<>("{\"countryOfResidence\": \"US\"}", headers), JsonNode.class);

        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("logo")).isEqualTo(logo);
        assertThat(rest.getForEntity(logo.path("url").asText(), byte[].class).getBody()).isEqualTo(before);
        assertThat(new JdbcTemplate(shard1).queryForObject(
                "SELECT count(*) FROM provider_logo WHERE account_id = ?", Integer.class, id)).isZero();
    }

    private void assertCurrentLogo(UUID id, JsonNode current) {
        assertThat(profile(id).path("logo")).isEqualTo(current);
        assertThat(rest.getForEntity(current.path("url").asText(), byte[].class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<JsonNode> upload(String providerId, byte[] content, String filename) {
        var file = new ByteArrayResource(content) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        var partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.IMAGE_PNG);
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new HttpEntity<>(file, partHeaders));
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (providerId != null) headers.set(ProfileController.PROVIDER_HEADER, providerId);
        return rest.exchange(UPLOAD, HttpMethod.PUT, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode profile(UUID id) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());
        return rest.exchange("/api/v1/providers/me/profile", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class)
                .getBody();
    }

    private int logoRows(UUID id) {
        return new JdbcTemplate(shard1).queryForObject("SELECT count(*) FROM provider_logo WHERE account_id = ?",
                Integer.class, id);
    }

    private static String code(ResponseEntity<JsonNode> response) {
        return response.getBody().at("/error/code").asText();
    }

    private static int alpha(BufferedImage image, int x, int y) {
        return image.getRGB(x, y) >>> 24;
    }

    private static BufferedImage solid(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        fill(image, 0, 0, width, height, color);
        return image;
    }

    private static void fill(BufferedImage image, int x, int y, int width, int height, Color color) {
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(x, y, width, height);
        g.dispose();
    }

    private static byte[] png(BufferedImage image) {
        return encode(image, "png");
    }

    private static byte[] jpeg(BufferedImage image) {
        return encode(image, "jpg");
    }

    private static byte[] encode(BufferedImage image, String format) {
        var out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, format, out)) throw new IllegalStateException("No writer for " + format);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * Case 1 of the re-review: a restart interval, the last scan's header, then an FF 02 "segment" that holds the
     * header {@code extra} more times. A walk by segment lengths jumps over them; the decoder drops FF 02 and reads on.
     */
    private static byte[] scansInAFakeSegment(byte[] jpeg, int extra) {
        int sos = lastScan(jpeg);
        byte[] header = Arrays.copyOfRange(jpeg, sos, sos + 2 + length(jpeg, sos));
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, sos);
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xDD, 0x00, 0x04, 0x00, 0x08});
        out.writeBytes(header);
        int fake = 2 + extra * header.length;
        out.writeBytes(new byte[] {(byte) 0xFF, 0x02, (byte) (fake >> 8), (byte) fake});
        for (int n = 0; n < extra; n++) out.writeBytes(header);
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD9});
        return out.toByteArray();
    }

    /** Case 2 of the re-review: SOI, the image's quantization and Huffman tables, and EOI. */
    private static byte[] tablesOnly(byte[] jpeg) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD8});
        for (int i = 2; i + 3 < jpeg.length && (jpeg[i + 1] & 0xFF) != 0xDA; i += 2 + length(jpeg, i)) {
            int marker = jpeg[i + 1] & 0xFF;
            if (marker == 0xDB || marker == 0xC4) out.write(jpeg, i, 2 + length(jpeg, i));
        }
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD9});
        return out.toByteArray();
    }

    /** Puts {@code bytes} of fixed pseudo-random data in APP15 segments right after SOI. */
    private static byte[] withRandomMetadata(byte[] jpeg, int bytes) {
        var random = new Random(238);
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        for (int left = bytes; left > 0; ) {
            int size = Math.min(left, 65_533);
            byte[] data = new byte[size];
            random.nextBytes(data);
            out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xEF, (byte) ((size + 2) >> 8), (byte) (size + 2)});
            out.writeBytes(data);
            left -= size;
        }
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static int pairs(byte[] bytes, int first, int second) {
        int count = 0;
        for (int i = 0; i + 1 < bytes.length; i++) {
            if ((bytes[i] & 0xFF) == first && (bytes[i + 1] & 0xFF) == second) count++;
        }
        return count;
    }

    /** {@code count} empty segments of type {@code marker} (FF xx 00 02, 4 bytes each) right after SOI. */
    private static byte[] withEmptySegments(byte[] jpeg, int marker, int count) {
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        for (int n = 0; n < count; n++) out.writeBytes(new byte[] {(byte) 0xFF, (byte) marker, 0x00, 0x02});
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static int lastScan(byte[] jpeg) {
        int sos = -1;
        for (int i = 2; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xDA) sos = i;
        }
        return sos;
    }

    private static int length(byte[] jpeg, int marker) {
        return ((jpeg[marker + 2] & 0xFF) << 8) | (jpeg[marker + 3] & 0xFF);
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] out = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }

    /** A JPEG whose last scan (SOS up to EOI) is repeated {@code extra} more times: tiny, but slow to decode. */
    private static byte[] repeatLastScan(byte[] jpeg, int extra) {
        int sos = -1;
        for (int i = 2; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xDA) sos = i;
        }
        int eoi = jpeg.length - 2;
        byte[] scan = Arrays.copyOfRange(jpeg, sos, eoi);
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, eoi);
        for (int n = 0; n < extra; n++) out.write(scan, 0, scan.length);
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private static byte[] progressiveJpeg(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var bytes = new ByteArrayOutputStream();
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

    /** Puts an EXIF APP1 segment with only the orientation tag right after the JFIF APP0 segment. */
    private static byte[] withExifOrientation(byte[] jpeg, int orientation) {
        int app0End = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        ByteBuffer app1 = ByteBuffer.allocate(36)
                .put((byte) 0xFF).put((byte) 0xE1).putShort((short) 34)
                .put("Exif".getBytes(StandardCharsets.US_ASCII)).put((byte) 0).put((byte) 0)
                .put("MM".getBytes(StandardCharsets.US_ASCII)).putShort((short) 42).putInt(8) // TIFF, big-endian
                .putShort((short) 1) // one IFD entry
                .putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0)
                .putInt(0); // no next IFD
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, app0End);
        out.write(app1.array(), 0, app1.capacity());
        out.write(jpeg, app0End, jpeg.length - app0End);
        return out.toByteArray();
    }

    /** RIFF and a VP8X chunk with the animation flag: enough to be recognised, nothing to decode. */
    private static byte[] animatedWebpHeader() {
        return ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(22)
                .put("WEBP".getBytes(StandardCharsets.US_ASCII))
                .put("VP8X".getBytes(StandardCharsets.US_ASCII)).putInt(10)
                .put((byte) 0x02).put(new byte[3]) // flags: animation
                .put(new byte[] {99, 0, 0, 99, 0, 0}) // canvas 100 x 100
                .array();
    }

    /** Only the signature and a valid IHDR chunk: enough for a reader to report the size, nothing to decode. */
    private static byte[] pngHeader(int width, int height) {
        ByteBuffer ihdr = ByteBuffer.allocate(17).put("IHDR".getBytes(StandardCharsets.US_ASCII))
                .putInt(width).putInt(height).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        CRC32 crc = new CRC32();
        crc.update(ihdr.array());
        return ByteBuffer.allocate(8 + 4 + 17 + 4)
                .put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})
                .putInt(13).put(ihdr.array()).putInt((int) crc.getValue()).array();
    }

    private UUID seed(String guardMode, String phone) {
        UUID accountId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        String email = accountId + "@example.test";
        var dir = new JdbcTemplate(directory);
        dir.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, 'seed', 'LOCAL', 'COMPLETE')
                """, attemptId);
        dir.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, 1, ?, 'PLACED')
                """, accountId, attemptId);
        dir.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, 'CURRENT'), ('PHONE', ?, ?, 'CURRENT')
                """, email, accountId, phone, accountId);
        var shard = new JdbcTemplate(shard1);
        shard.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email, phone,
                                              auth_method, password_hash, account_status)
                VALUES (?, 'Sunrise Homestay', '12 Le Loi, District 1', 'VN', ?, ?, 'LOCAL', 'seeded-hash', 'ACTIVE')
                """, accountId, email, phone);
        shard.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, ?)", accountId, guardMode);
        return accountId;
    }
}
