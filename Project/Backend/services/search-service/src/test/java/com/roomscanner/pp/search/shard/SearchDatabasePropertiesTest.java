package com.roomscanner.pp.search.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import com.roomscanner.pp.search.shard.SearchDatabaseProperties.Connection;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class SearchDatabasePropertiesTest {

    private static final Connection DATABASE = new Connection("jdbc:postgresql://db/search", "search", "s3cret");

    @Test
    void readsCountryCodesInAnyCase() {
        var properties = new SearchDatabaseProperties(DATABASE, Map.of("jp", DATABASE));

        assertThat(properties.countries()).containsOnlyKeys("JP");
    }

    @Test
    void refusesNoCountryAWrongCodeAndTheSameCountryTwice() {
        assertThatThrownBy(() -> new SearchDatabaseProperties(DATABASE, Map.of()))
                .hasMessageContaining("at least one country");
        assertThatThrownBy(() -> new SearchDatabaseProperties(DATABASE, Map.of("VNM", DATABASE)))
                .hasMessageContaining("VNM");
        assertThatThrownBy(() -> new SearchDatabaseProperties(DATABASE, Map.of("vn", DATABASE, "VN", DATABASE)))
                .hasMessageContaining("VN twice");
    }

    @Test
    void namesTheDatabaseWithoutAUrl() {
        assertThatThrownBy(() -> new SearchDatabaseProperties(DATABASE, Map.of("JP", new Connection(null, "a", "b"))))
                .hasMessageContaining("search.databases.countries.JP.url");
    }

    @Test
    void readsACountryFromEnvironmentVariables() {
        var environment = new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "SEARCH_DATABASES_DIRECTORY_URL", "jdbc:directory",
                "SEARCH_DATABASES_COUNTRIES_JP_URL", "jdbc:jp",
                "SEARCH_DATABASES_COUNTRIES_JP_USERNAME", "user",
                "SEARCH_DATABASES_COUNTRIES_JP_PASSWORD", "secret"));

        var properties = new Binder(ConfigurationPropertySources.from(environment))
                .bind("search.databases", SearchDatabaseProperties.class).get();

        assertThat(properties.countries()).containsExactly(Map.entry("JP", new Connection("jdbc:jp", "user", "secret")));
    }

    @Test
    void neverPrintsThePassword() {
        assertThat(new SearchDatabaseProperties(DATABASE, Map.of("VN", DATABASE)).toString())
                .doesNotContain("s3cret");
    }
}
