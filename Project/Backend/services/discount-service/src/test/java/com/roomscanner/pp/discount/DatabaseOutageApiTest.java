package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * #313 (from #308, point 19): a database that hangs. The container is paused, so connections open but nothing
 * answers, which is the worst case: a stopped database at least refuses the connection at once. The timeouts are the
 * ones in application.yml, not test values.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "discount.responder.enabled=false",
        "discount.room-events.enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
class DatabaseOutageApiTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    MockMvc mvc;

    private final UUID provider = UUID.randomUUID();

    /** In its own thread, so a missing timeout fails the test instead of hanging the build. */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aDatabaseThatHangsGetsARetryable503WithinThreeSecondsAndTheServiceRecovers() throws Exception {
        assertThat(packages().getStatus()).isEqualTo(200);

        var docker = postgres.getDockerClient();
        docker.pauseContainerCmd(postgres.getContainerId()).exec();
        try {
            // The first request still gets a pooled connection, so it tests the socketTimeout. The second one finds no
            // working connection and tests the pool's connection-timeout (#314 review): without it, it takes 30 s.
            for (String request : new String[] {"first", "second"}) {
                long start = System.nanoTime();
                MockHttpServletResponse answer = packages();
                Duration took = Duration.ofNanos(System.nanoTime() - start);

                assertThat(answer.getStatus()).as(request).isEqualTo(503);
                assertThat(answer.getHeader("Retry-After")).as(request).isEqualTo("5");
                assertThat(answer.getContentAsString()).as(request)
                        .contains("\"code\":\"TEMPORARILY_UNAVAILABLE\"")
                        .contains("\"retryable\":true");
                assertThat(took).as(request).isLessThan(Duration.ofSeconds(3)); // Hikari's default would be 30 s
            }
        } finally {
            docker.unpauseContainerCmd(postgres.getContainerId()).exec();
        }

        // Broken connections are replaced, so the next requests work again without a restart.
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        int status;
        do {
            status = packages().getStatus();
        } while (status != 200 && System.nanoTime() < deadline);
        assertThat(status).isEqualTo(200);
    }

    private MockHttpServletResponse packages() throws Exception {
        return mvc.perform(get("/api/v1/discounts/packages").header("X-Provider-Id", provider)).andReturn().getResponse();
    }
}
