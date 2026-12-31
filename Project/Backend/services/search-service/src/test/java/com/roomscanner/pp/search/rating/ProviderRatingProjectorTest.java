package com.roomscanner.pp.search.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.query.ListingQuery;
import com.roomscanner.pp.search.query.ProviderSummary;
import com.roomscanner.pp.search.query.SearchCriteria;
import com.roomscanner.pp.search.query.SearchRepository;
import com.roomscanner.pp.search.query.SearchService;
import com.roomscanner.pp.search.query.Stay;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** M2-64 on real PostgreSQL: a provider's rating from the Rating Service in every country's search database. */
class ProviderRatingProjectorTest extends SearchDatabasesTestSupport {

    private static final Instant MORNING = Instant.parse("2026-12-29T09:00:00Z");

    private final ProviderRatingProjector projector = new ProviderRatingProjector(DATABASES, ROUTER);
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final UUID provider = UUID.randomUUID();

    @Test
    void aRatingIsStoredInEveryCountry() {
        projector.apply(rating("4.6", 10, MORNING));

        for (String country : List.of("VN", "US")) {
            assertThat(stored(country)).as(country).containsExactly(new BigDecimal("4.60"), 10);
        }
    }

    @Test
    void theSameEventTwiceOrAnOlderOneChangesNothingAndANewerOneReplacesIt() {
        projector.apply(rating("4.6", 10, MORNING));
        projector.apply(rating("4.6", 10, MORNING));
        projector.apply(rating("3.0", 2, MORNING.minus(Duration.ofHours(1)))); // a late older answer
        assertThat(stored("VN")).containsExactly(new BigDecimal("4.60"), 10);
        assertThat(refreshedAt("VN")).isEqualTo(MORNING);

        projector.apply(rating("4.7", 11, MORNING.plus(Duration.ofMinutes(10))));

        for (String country : List.of("VN", "US")) {
            assertThat(stored(country)).as(country).containsExactly(new BigDecimal("4.70"), 11);
        }
    }

    @Test
    void aProviderWithoutReviewsHasNoRatingAndCountZeroNeverZeroStars() {
        projector.apply(convert(payload("0", 0))); // even if a sender wrote 0 stars

        assertThat(stored("VN")).containsExactly(null, 0);
    }

    @Test
    void searchShowsTheSameAverageAndCount() {
        JdbcTemplate vietnam = ROUTER.forCountry("VN");
        UUID rated = providerOf(vietnam, addRoom(vietnam, "VN", "Lotus"));
        UUID unrated = providerOf(vietnam, addRoom(vietnam, "VN", "Mai"));
        projector.apply(new ProviderRatingUpdated(rated, new BigDecimal("4.6"), 10, MORNING));
        projector.apply(new ProviderRatingUpdated(unrated, null, 0, MORNING));

        List<ProviderSummary> found = new SearchService(new SearchRepository(ROUTER)).findProviders(new SearchCriteria(
                new ListingQuery("VN", "da-nang", "", Set.of(), Set.of(), Set.of()),
                new Stay(LocalDate.parse("2027-01-10"), LocalDate.parse("2027-01-12")), 2, 0, 1), null, 10).items();

        assertThat(found).filteredOn(summary -> summary.providerId().equals(rated)).singleElement()
                .satisfies(summary -> {
                    assertThat(summary.overallRating()).isEqualByComparingTo("4.6");
                    assertThat(summary.ratingCount()).isEqualTo(10);
                });
        assertThat(found).filteredOn(summary -> summary.providerId().equals(unrated)).singleElement()
                .satisfies(summary -> {
                    assertThat(summary.overallRating()).isNull();
                    assertThat(summary.ratingCount()).isZero();
                });
    }

    @Test
    void theAverageKeepsTheTwoDecimalsOfTheRatingService() {
        projector.apply(rating("4.64", 12, MORNING));

        for (String country : List.of("VN", "US")) {
            assertThat(stored(country)).as(country).containsExactly(new BigDecimal("4.64"), 12);
        }
    }

    @Test
    void aCountryThatIsDownDoesNotHoldBackTheOthersAndTheEventIsTriedAgain() {
        ProviderRatingProjector usDown = new ProviderRatingProjector(DATABASES, new SearchShardRouter(DATABASES) {
            @Override
            public JdbcTemplate forCountry(String country) {
                if (country.equals("US")) {
                    throw new SearchDatabaseUnavailableException("US");
                }
                return super.forCountry(country);
            }
        });

        assertThatThrownBy(() -> usDown.apply(rating("4.6", 10, MORNING)))
                .isInstanceOf(SearchDatabaseUnavailableException.class); // the error handler tries again
        assertThat(stored("VN")).containsExactly(new BigDecimal("4.60"), 10); // US comes first, VN is written anyway
        assertThat(stored("US")).isEmpty();

        projector.apply(rating("4.6", 10, MORNING)); // the retry once US is back
        assertThat(stored("US")).containsExactly(new BigDecimal("4.60"), 10);
        assertThat(stored("VN")).containsExactly(new BigDecimal("4.60"), 10);
    }

    @Test
    void whenOneCountryRefusesForGoodAndAnotherIsOnlyDownTheEventIsTriedAgain() {
        ProviderRatingProjector mixed = new ProviderRatingProjector(DATABASES, new SearchShardRouter(DATABASES) {
            @Override
            public JdbcTemplate forCountry(String country) {
                if (country.equals("US")) { // comes first, refuses for good
                    throw new DataIntegrityViolationException("refused");
                }
                throw new SearchDatabaseUnavailableException(country);
            }
        });

        assertThatThrownBy(() -> mixed.apply(rating("4.6", 10, MORNING)))
                .isInstanceOf(SearchDatabaseUnavailableException.class) // retried, not set aside
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .hasOnlyElementsOfType(DataIntegrityViolationException.class));
    }

    @ParameterizedTest // rating, count
    @CsvSource({"5.1, 3", "-0.1, 3", ", 3", "4.0, -1"})
    void aRatingThatCannotBeRightIsRefused(String rating, int count) {
        assertThatThrownBy(() -> convert(payload(rating, count))).isInstanceOf(InvalidEnvelopeException.class);
    }

    @Test
    void anEventWithoutItsProviderCountOrTimeIsRefused() {
        for (String field : List.of("providerId", "ratingCount", "refreshedAt")) {
            Map<String, Object> payload = payload("4.0", 3);
            payload.remove(field);
            assertThatThrownBy(() -> convert(payload)).as(field).isInstanceOf(InvalidEnvelopeException.class);
        }
    }

    private ProviderRatingUpdated rating(String average, int count, Instant refreshedAt) {
        return new ProviderRatingUpdated(provider, new BigDecimal(average), count, refreshedAt);
    }

    /** The payload as the Rating Service sends it. */
    private Map<String, Object> payload(String rating, int count) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("providerId", provider.toString());
        payload.put("overallRating", rating == null ? null : new BigDecimal(rating));
        payload.put("ratingCount", count);
        payload.put("refreshedAt", MORNING.toString());
        return payload;
    }

    private ProviderRatingUpdated convert(Map<String, Object> payload) {
        return codec.convert(codec.toTree(payload), ProviderRatingUpdated.class);
    }

    private List<Object> stored(String country) {
        return ROUTER.forCountry(country).query(
                "SELECT overall_rating, rating_count FROM search_provider_rating WHERE provider_id = ?",
                (row, index) -> Arrays.asList(row.getBigDecimal(1), (Object) row.getInt(2)), provider)
                .stream().findFirst().orElse(List.of());
    }

    private Instant refreshedAt(String country) {
        return ROUTER.forCountry(country).queryForObject(
                "SELECT refreshed_at FROM search_provider_rating WHERE provider_id = ?", Timestamp.class,
                provider).toInstant();
    }

    private static UUID providerOf(JdbcTemplate database, UUID room) {
        return database.queryForObject("SELECT provider_id FROM search_listing WHERE room_id = ?", UUID.class, room);
    }
}
