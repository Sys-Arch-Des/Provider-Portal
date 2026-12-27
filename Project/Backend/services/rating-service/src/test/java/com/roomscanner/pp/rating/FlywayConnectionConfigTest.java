package com.roomscanner.pp.rating;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * Flyway's own connection, read from application.yml. The Spring tests cannot show it: with {@code @ServiceConnection}
 * Spring Boot hands Flyway the container's details whatever application.yml says, so removing {@code spring.flyway.url}
 * would leave them green. This test fails instead (M2-38c review follow-up on #215).
 */
class FlywayConnectionConfigTest {

    private static final Map<String, Object> DEPLOYED = Map.of(
            "RATING_DB_URL", "jdbc:postgresql://rating-db:5432/rating",
            "RATING_DB_USER", "rating_app",
            "RATING_DB_PASSWORD", "from-the-env-file");

    @Test
    void flywayHasItsOwnConnectionToTheSameDatabaseAsThePool() throws IOException {
        for (Map<String, Object> variables : List.of(DEPLOYED, Map.<String, Object>of())) {
            StandardEnvironment env = environment(variables);

            assertThat(env.getProperty("spring.flyway.url"))
                    .as("spring.flyway.url, with %s", variables.keySet())
                    .isNotBlank()
                    .isEqualTo(env.getProperty("spring.datasource.url"));
            assertThat(env.getProperty("spring.flyway.user")).isEqualTo(env.getProperty("spring.datasource.username"));
            assertThat(env.getProperty("spring.flyway.password")).isEqualTo(env.getProperty("spring.datasource.password"));
        }
        assertThat(environment(DEPLOYED).getProperty("spring.flyway.url")).isEqualTo("jdbc:postgresql://rating-db:5432/rating");
    }

    @Test
    void theFiveSecondSocketTimeoutIsOnThePoolOnlyNotOnFlyway() throws IOException {
        StandardEnvironment env = environment(DEPLOYED);

        assertThat(env.getProperty("spring.datasource.hikari.data-source-properties.socketTimeout")).isEqualTo("5");
        // A migration may run longer than 5 s: Flyway's URL must not carry the pool's timeout.
        assertThat(env.getProperty("spring.flyway.url")).doesNotContainIgnoringCase("socketTimeout");
    }

    private static StandardEnvironment environment(Map<String, Object> variables) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        // Only application.yml and the given variables, not the variables of the machine running the test.
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        for (PropertySource<?> source : new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        env.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        return env;
    }
}
