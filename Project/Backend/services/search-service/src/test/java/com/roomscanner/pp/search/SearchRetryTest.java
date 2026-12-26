package com.roomscanner.pp.search;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** The running service, started before one of its databases exists. */
class SearchRetryTest extends SearchDatabasesTestSupport {

    @Test
    void theServiceStartsWithoutACountryAndOpensItLaterByItself() {
        List<String> args = new ArrayList<>(List.of("--server.port=0", "--eureka.client.enabled=false",
                "--search.databases.retry-interval=200ms", "--spring.kafka.bootstrap-servers=localhost:1"));
        args.addAll(database("directory", "search_directory"));
        args.addAll(database("countries.US", "search_us"));
        args.addAll(database("countries.VN", "search_retry"));

        try (var service = new SpringApplicationBuilder(SearchServiceApplication.class).run(args.toArray(String[]::new))) {
            var router = service.getBean(SearchShardRouter.class);
            assertThatThrownBy(() -> router.forCountry("VN")).isInstanceOf(SearchDatabaseUnavailableException.class);

            createDatabase("search_retry");

            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThatCode(() -> router.forCountry("VN")).doesNotThrowAnyException());
        }
    }

    private static List<String> database(String name, String database) {
        var connection = connection(database);
        String prefix = "--search.databases." + name + ".";
        return List.of(prefix + "url=" + connection.url(), prefix + "username=" + connection.username(),
                prefix + "password=" + connection.password());
    }
}
