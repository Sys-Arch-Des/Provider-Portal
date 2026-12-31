package com.roomscanner.pp.room.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.branch.BranchRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

/** The schema on both shards, and the rules that keep a country's data on its own shard. */
class RoomShardsTest extends RoomServiceTestSupport {

    @Autowired
    private Shards shards;

    @Autowired
    private BranchRepository branches;

    @ParameterizedTest
    @ValueSource(strings = {"VN", "US"})
    void everyShardHasAllTablesAndTheReferenceData(String country) {
        assertThat(shard(country).queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class))
                .containsExactlyInAnyOrder("flyway_schema_history", "flyway_schema_history_pp_messaging", "branch", "room", "room_image", "amenity",
                        "room_amenity", "branch_archive", "room_archive", "room_archive_request", "provider_snapshot", "service_city",
                        "outbox_event", "inbox_message");
        assertThat(count(country, "amenity")).isEqualTo(7);
        assertThat(count(country, "service_city")).isEqualTo(7);
    }

    /** Hibernate validates the entities against the first shard only, so the other one must have the same columns. */
    @Test
    void bothShardsHaveTheSameColumns() {
        String columns = """
                SELECT table_name, column_name, data_type, udt_name, character_maximum_length,
                       numeric_precision, numeric_scale, is_nullable
                FROM information_schema.columns WHERE table_schema = 'public' ORDER BY table_name, column_name""";

        assertThat(shard("US").queryForList(columns)).isNotEmpty().isEqualTo(shard("VN").queryForList(columns));
    }

    @Test
    void aShardRejectsABranchOfTheOtherCountry() {
        assertThatThrownBy(() -> insertBranch("US", "hcmc", "VN"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("branch_shard_country");
    }

    @Test
    void aCityCantBeSavedWithAnotherCountry() {
        assertThatThrownBy(() -> insertBranch("VN", "new-york", "VN"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("branch_city_fk");
    }

    @Test
    void databaseWorkWithoutAShardFails() {
        assertThatThrownBy(() -> branches.count()).rootCause().hasMessageContaining("No shard chosen");
    }

    @Test
    void oneTransactionCantUseTwoShards() {
        assertThatThrownBy(() -> shards.write("VN", () -> shards.read("US", branches::count)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("second shard");
    }

    private void insertBranch(String shard, String city, String country) {
        UUID provider = UUID.randomUUID();
        shard(shard).update("INSERT INTO provider_snapshot (provider_id) VALUES (?)", provider);
        shard(shard).update("""
                INSERT INTO branch (branch_id, provider_id, name, address_line, city_code, country_code, postcode,
                    phone, version, created_at, updated_at)
                VALUES (?, ?, 'Branch', '1 Road', ?, ?, '700000', '0123456', 1, now(), now())
                """, UUID.randomUUID(), provider, city, country);
    }
}
