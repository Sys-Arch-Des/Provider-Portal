package com.roomscanner.pp.room.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * {@link MinioImageStorage} against the photo storage of {@code docker-compose.yml}: the same image, command and
 * settings. Keep them the same in both places.
 */
class StoredPhotosTest {

    private static final String IMAGE = "versity/versitygw:v1.12.0";
    private static final String ACCESS_KEY = "room-service";
    private static final String SECRET_KEY = "only-for-this-test";
    private static final byte[] PHOTO = {'R', 'I', 'F', 'F', 1, 2, 3};

    private static final String VOLUME = "stored-photos-test-" + UUID.randomUUID();

    private final HttpClient browser = HttpClient.newHttpClient();
    private final String key = "rooms/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".webp";

    @AfterAll
    static void removeTheVolume() {
        DockerClientFactory.instance().client().removeVolumeCmd(VOLUME).exec();
    }

    /** A photo is loaded by a browser without a password, and is still there in a new container on the same volume. */
    @Test
    void aPhotoIsReadByEveryoneAndSurvivesANewContainer() throws Exception {
        try (GenericContainer<?> first = storage()) {
            ImageStorage images = roomService(first, SECRET_KEY);
            images.put(key, PHOTO, "image/webp");

            HttpResponse<byte[]> photo = send(HttpRequest.newBuilder(URI.create(images.publicUrl(key))));
            assertThat(photo.statusCode()).isEqualTo(200);
            assertThat(photo.body()).isEqualTo(PHOTO);
            assertThat(photo.headers().firstValue("Content-Type")).hasValue("image/webp");
            assertThat(photo.headers().firstValue("Cache-Control")).hasValue("public, max-age=31536000, immutable");
        }
        try (GenericContainer<?> second = storage()) {
            ImageStorage images = roomService(second, SECRET_KEY);
            assertThat(send(HttpRequest.newBuilder(URI.create(images.publicUrl(key)))).body()).isEqualTo(PHOTO);

            images.put(key + "2", PHOTO, "image/webp"); // the bucket exists already
            images.delete(key);
            assertThat(send(HttpRequest.newBuilder(URI.create(images.publicUrl(key)))).statusCode()).isNotEqualTo(200);
            assertThat(send(HttpRequest.newBuilder(URI.create(images.publicUrl(key + "2")))).statusCode()).isEqualTo(200);
        }
    }

    /** Without the password nobody can add, replace, remove or list photos. */
    @Test
    void onlyTheServiceCanChangeOrListPhotos() throws Exception {
        try (GenericContainer<?> container = storage()) {
            ImageStorage images = roomService(container, SECRET_KEY);
            images.put(key, PHOTO, "image/webp");
            URI photo = URI.create(images.publicUrl(key));
            URI bucket = URI.create(images.publicUrl("").replaceAll("/$", ""));

            assertThat(send(HttpRequest.newBuilder(photo).PUT(BodyPublishers.ofString("other"))).statusCode()).isEqualTo(403);
            assertThat(send(HttpRequest.newBuilder(photo).DELETE()).statusCode()).isEqualTo(403);
            assertThat(send(HttpRequest.newBuilder(bucket)).statusCode()).isEqualTo(403);
            assertThat(send(HttpRequest.newBuilder(URI.create(bucket + "/?list-type=2"))).statusCode()).isEqualTo(403);
            assertThatThrownBy(() -> roomService(container, "wrong").put(key, new byte[] {9}, "image/webp"))
                    .isInstanceOf(ImageStorageException.class);
            assertThat(send(HttpRequest.newBuilder(photo)).body()).isEqualTo(PHOTO);
        }
    }

    private static GenericContainer<?> storage() {
        GenericContainer<?> container = new GenericContainer<>(IMAGE)
                .withEnv("ROOT_ACCESS_KEY", ACCESS_KEY)
                .withEnv("ROOT_SECRET_KEY", SECRET_KEY)
                .withCommand("--port", ":9000", "--health", "/health", "posix", "--fsync", "/data")
                .withCreateContainerCmdModifier(create -> {
                    HostConfig host = Objects.requireNonNull(create.getHostConfig());
                    host.withBinds(new Bind(VOLUME, new Volume("/data")));
                })
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/health").withStartupTimeout(Duration.ofSeconds(60)));
        container.start();
        return container;
    }

    private static ImageStorage roomService(GenericContainer<?> container, String secretKey) {
        String address = "http://" + container.getHost() + ":" + container.getMappedPort(9000);
        return new MinioImageStorage(new RoomImageProperties(address, ACCESS_KEY, secretKey, "room-images",
                address + "/room-images", DataSize.ofMegabytes(10), 10, 1600, 400, 0.8f, 2, Duration.ofSeconds(3)));
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request) throws Exception {
        return browser.send(request.timeout(Duration.ofSeconds(10)).build(), BodyHandlers.ofByteArray());
    }
}
