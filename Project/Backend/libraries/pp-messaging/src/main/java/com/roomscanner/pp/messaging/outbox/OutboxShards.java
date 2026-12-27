package com.roomscanner.pp.messaging.outbox;

import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * The databases of a sharded service, for the outbox. A sharded service declares one bean of this type and
 * {@code pp-messaging} wires the rest (see {@code PpMessagingShardedOutboxAutoConfiguration}): the outbox tables in
 * every shard, one {@link OutboxWriter} over {@code routing}, and one {@link OutboxRelay} per shard.
 *
 * @param routing the routing DataSource the service's transactions run on, so the event row lands in the same
 *                transaction and shard as the change
 * @param shards  every shard, keyed by any identifier (for example the country code)
 */
public record OutboxShards(DataSource routing, Map<String, DataSource> shards) {

    public OutboxShards {
        Objects.requireNonNull(routing, "routing");
        if (shards == null || shards.isEmpty()) {
            throw new IllegalArgumentException("A sharded outbox needs at least one shard");
        }
        shards = Map.copyOf(shards);
    }
}
