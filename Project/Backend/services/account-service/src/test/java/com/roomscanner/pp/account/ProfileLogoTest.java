package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;

import javax.imageio.ImageIO;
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
