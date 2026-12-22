# pp-messaging

The Kafka library every Provider Portal service uses to talk to Customer Portal and to each other. It follows the PP and CP API contracts (v0.6, §1-2 and §8) and is wire-compatible with Team 14's `cp-messaging`.

| You want to | Use |
|---|---|
| Ask another system and wait for the answer | `RequestReplyClient` |
| Answer requests that arrive on a Kafka topic | `RequestResponder` |
| Publish an event that must not be lost or sent for a change that rolled back | `OutboxWriter` + `OutboxRelay` (outbox) |
| Handle an incoming message once even if Kafka delivers it twice | `InboxDeduplicator` (inbox) |

Topic names and message types for every operation are in `KafkaOperations` (and `Topics`). Never write them as strings in a service.

## Message format

Every message is a JSON envelope in the Kafka value; the Kafka key is the business ID (same key on every resend, so all attempts land on the same partition).

```json
{ "messageId": "…", "correlationId": "…", "type": "provider.search.request",
  "timestamp": "2026-12-15T09:00:00Z", "attempt": 1, "payload": { } }
```

- A reply's `payload` is exactly one of `{ "data": … }` or `{ "error": { "code", "message", "retryable" } }`.
- **Events always carry a `correlationId`** (a deviation from contract §1.2 that CP's decoder requires; raised with Team 14).
- Error codes are `pp-common`'s `ErrorCode`. Only `TEMPORARILY_UNAVAILABLE` is retryable.

## Set up

Add `pp-messaging` to the service's `pom.xml` (and Flyway, JDBC and the PostgreSQL driver if it uses the outbox or inbox: they are optional dependencies of this library). A service with `spring-kafka` and `spring.kafka.bootstrap-servers` gets the beans automatically.

| Setting (`pp.messaging.*`) | Default | Meaning |
|---|---|---|
| `reply-topics` | none | Reply topics this service waits on when it asks (e.g. `rs.cp.customer.response` for CP-04) |
| `reply-consumer-group` | `rs.pp.<app>.replies.<INSTANCE>` | One group per instance, so every instance sees every reply. It must start with `rs.pp.`: the Machine 4 broker lets `pp` read only such groups |
| `request-consumer-group` | `rs.pp.<app without -service>` | Instances of a service share requests |
| `retry.max-resends` / `retry.reply-timeout` | `3` / `5s` | Decision D1: first send plus three resends, 5 s each |
| `retry.ready-timeout` | `10s` | First request waits this long for the reply listener to be positioned |
| `producer-max-block` | `5s` | A missing topic or down broker cannot stall for a minute |
| `outbox.enabled` | `false` | Turn on the outbox, inbox and relay for a service with one database |
| `outbox.poll-interval` / `batch-size` / `send-timeout` | `500ms` / `100` / `10s` | Relay settings |
| `outbox.migrate-schema` | `true` | Create the library's tables on start |

Broker address and login come from `spring.kafka.*`. For Machine 4 see `pp-messaging-machine4.yml` (the password is an environment variable, never in git). The library never creates topics: the Machine 4 operator does.

## Ask (request/reply)

```java
@Service
class RoomLookup {
    private final RequestReplyClient client;

    CompletionStage<RequestOutcome<JsonNode>> membership(String customerId) {
        return client.request(KafkaOperations.CP_04_MEMBERSHIP, customerId, Map.of("customerId", customerId));
    }
}
```

The outcome is one of:

- `Success(data)`: the reply matched by `correlationId` **and** reply type.
- `ErrorReply(error)`: the other side refused, with its code and `retryable` flag.
- `Unknown`: nothing came back after **4 sends** (1 + 3 resends, 5 s apart, same `correlationId`, new `messageId`, `attempt` + 1). **A timeout is never a rejection**: the other side may have processed it. Reconcile (for example with PP-06b) instead of retrying a write blindly.

List the reply topics under `pp.messaging.reply-topics`, otherwise nothing reads the replies.

A call with its own time budget passes a `RetryPolicy`, used for that request only: `client.request(CP_04_MEMBERSHIP, id, payload, Data.class, new RetryPolicy(0, Duration.ofSeconds(2)))` sends once and ends as `Unknown` after 2 s (D24). Right after a start, the first send can also wait for the reply listener (`ready-timeout`), so bound the wait on the future too.

## Answer (responder)

```java
@Configuration
class SearchAnswers {
    SearchAnswers(RequestResponder responder, SearchService search) {
        responder.on(KafkaOperations.PP_01_SEARCH_PROVIDERS, payload -> Reply.ok(search.find(payload)));
    }
}
```

The reply goes to the operation's reply topic with the request's `correlationId`, `attempt` and key. Return `Reply.failed(ErrorCode.FORBIDDEN, "…")` for a business refusal. An exception becomes a retryable `TEMPORARILY_UNAVAILABLE` reply. A request of an unknown type is logged and dropped (the contract allows `UNSUPPORTED_MESSAGE_TYPE` only when a reply can be routed). Delivery is at least once, so **handlers must be idempotent**.

## Publish an event (outbox)

An event must exist if and only if the change committed. Write it in the **same transaction and the same database** as the change; the relay publishes it afterwards.

```java
@Transactional
public Room create(RoomRequest request) {
    Room room = rooms.save(new Room(request));
    outbox.enqueueEvent(ROOM_EVENTS, room.id().toString(), "room.upserted", RoomUpserted.of(room)); // ROOM_EVENTS = "pp.room.events"
    return room;
}
```

- `enqueueEvent(topic, key, type, payload)` builds the envelope and returns it. `enqueue(topic, key, envelope)` takes one you built.
- Called outside a transaction on that database it throws, so a rolled-back change can never leave an event.
- The relay (`OutboxRelay`) publishes after commit: one instance at a time per database (advisory lock), **in order per key**, a refused row is retried after 1, 2, 4 … 256, then 300 s and holds back only later rows of the same key, and the stored envelope is sent unchanged (same `messageId` on every retry). From the 10th failure it logs at ERROR. Published rows stay in the table.
- A run is bounded by `send-timeout`, **including the time a send call itself blocks** (`producer-max-block`): no new send starts after it, rows not started stay untouched for the next run, and once one send of a topic fails at once the rest of that topic is skipped for the run. With a dead broker a run therefore ends in about `send-timeout`, not in minutes. Keep `producer-max-block` below `send-timeout`. Each shard's relay runs on its own thread, so a stalled shard does not delay the others.
- Delivery is **at least once**: a crash between the broker's acknowledgement and the database update sends the event again. Consumers use the inbox.

Turn it on with `pp.messaging.outbox.enabled=true` (single database). The tables come from `db/pp-messaging/V1__outbox_inbox.sql`, in the library's own Flyway history table `flyway_schema_history_pp_messaging`, so they never clash with the service's own migrations and a database that already has tables is accepted.

### A sharded service (room, booking)

The outbox row must be in the **shard** that holds the change, so a sharded service has one outbox per shard. Leave `outbox.enabled` off and declare one `OutboxShards` bean: `PpMessagingShardedOutboxAutoConfiguration` does the rest.

```java
@Bean
OutboxShards outboxShards(ShardRoutingDataSource routing, RoomDatabases databases) {
    return new OutboxShards(routing, databases.shards());   // routing DataSource + every shard by key
}
```

From that bean the library:

- creates the outbox and inbox tables in every shard (`pp.messaging.outbox.migrate-schema`, default `true`);
- builds one `OutboxWriter` over the routing DataSource, so the row is written in the transaction and shard of the change;
- builds one `OutboxRelay` per shard, all in one `OutboxRelayScheduler`, each on its own thread. `poll-interval`, `batch-size` and `send-timeout` apply to every relay.

Inject `OutboxWriter` and call it inside the shard's transaction. A writer used outside a transaction is refused. One shard failing does not stop the others.

## Receive once (inbox)

```java
@KafkaListener(topics = "pp.room.events", groupId = "rs.pp.search.room-events") // not rs.pp.search: that is the request listener's group
void onRoomEvent(String json) {
    MessageEnvelope<JsonNode> message = codec.decode(json);
    inbox.processOnce("search-service", message, () -> projection.apply(message.payload()));
}
```

`processOnce` runs the handler unless this consumer already handled that `messageId`; the claim and the handler share one transaction, so a failing handler leaves no claim and the redelivery runs again. It returns `false` for a duplicate. The inbox skips the same message only: two different messages about the same room (different `messageId`) are still the handler's job (use the event's `sourceVersion`).

## Run the tests

```bash
cd Project/Backend && ./mvnw -pl libraries/pp-messaging -am test
```

Docker is needed: the integration tests start Kafka 4.1.1 and PostgreSQL 17 with Testcontainers. `OutboxToInboxKafkaTest` is the working sample of the whole path (write in a transaction → relay → Kafka → consumer → inbox, including a duplicate delivery).

## Known limits

- **PP-09 is not a plain request/reply.** The contract and the C4 diagram publish it through the booking outbox. Do not send it with `RequestReplyClient` (which only matches requests it registered itself); M2-12 decides how its replies are matched and resent.
- **Internal `pp.*` topics** (such as `pp.room.events`) are not in the Machine 4 provisioning script, which only grants the `rs.*` topics. Where they live is an open point with Team 14 (G3).
- On JDK 21 a Kafka send can pin its carrier thread while it waits for metadata, up to `producer-max-block`.

- `outbox_event.payload` is `jsonb`, which does not keep the order of the envelope's fields. Consumers must not depend on field order.
- The relay holds its database transaction (and the lock) while it talks to the broker, about `send-timeout` at most.
- Published rows are not deleted yet.
- A row is retried forever; there is no dead-letter state (the log turns to ERROR from the 10th failure), same as `cp-messaging`.
