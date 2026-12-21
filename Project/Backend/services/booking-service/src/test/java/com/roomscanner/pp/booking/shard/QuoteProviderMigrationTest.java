package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class QuoteProviderMigrationTest extends BookingDatabasesTestSupport {

    @Test
    void upgradeFreezesEachExistingQuotesProviderAndPreservesQuoteData() {
        var connection = databaseWithAnExistingTable("quote_upgrade", "CREATE TABLE messaging_probe (id int)");
        var source = new DriverManagerDataSource(connection.url(), connection.username(), connection.password());
        Flyway.configure().dataSource(source).locations("classpath:db/shard")
                .baselineOnMigrate(true).baselineVersion("0").target("1").load().migrate();
        var db = new JdbcTemplate(source);
        db.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable,
                    quantity, capacity, price_amount, currency, timezone, source_version)
                SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), name, 'ACTIVE', true,
                    3, 2, 12000, 'USD', 'UTC', 1 FROM (VALUES ('A'), ('B')) rooms(name)
                """);
        db.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, expires_at)
                SELECT gen_random_uuid(), 'platform-14', name, repeat('a', 64), 'c-9', branch_id, room_id,
                    current_date, current_date + 1, 1, 1, 0, 'STANDARD', 12000, 12000, 'USD',
                    CASE WHEN name = 'A' THEN 'HELD' ELSE 'EXPIRED' END, now() FROM room_snapshot
                """);
        var before = db.queryForList("""
                SELECT q.*, r.provider_id FROM booking_quote q JOIN room_snapshot r USING (room_id)
                ORDER BY q.quote_request_id
                """);
        assertThat(before).hasSize(2);

        Flyway.configure().dataSource(source).locations("classpath:db/shard").target("2").load().migrate();
        db.update("UPDATE room_snapshot SET provider_id = ?", UUID.randomUUID());
        assertThat(db.queryForList("SELECT * FROM booking_quote ORDER BY quote_request_id")).isEqualTo(before);
        assertThatThrownBy(() -> db.update("UPDATE booking_quote SET provider_id = NULL"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
