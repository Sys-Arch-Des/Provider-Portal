package com.roomscanner.pp.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Finds the shard for an email in Redis and falls back to the directory. A route only says where to look:
 * the shard still checks that the account owns the email, so a wrong or old route cannot sign anyone in.
 *
 * <p>Until Redis has answered, and after it fails, one sign-in at a time tries it and the others read the directory.
 * The Redis client opens its connection under a lock, so without this they would wait for a silent Redis one by one.
 */
@Primary
@Component
final class RedisLoginRouteResolver implements LoginRouteResolver {
    /** The longest time an old route can stay after the email or the shard of an account changes. */
    static final Duration ROUTE_LIFETIME = Duration.ofMinutes(5);

    /** How long sign-ins skip Redis after it fails, before one of them tries it again. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(RedisLoginRouteResolver.class);
    private static final String EMAIL = "pp:route:email:";

    private final DirectoryLoginRouteResolver directory;
    private final StringRedisTemplate redis;
    private final AccountShardDataSources shards;
    private final Clock clock;
    private final AtomicBoolean trying = new AtomicBoolean();
    private volatile boolean answering;
    private volatile Instant retryAt = Instant.MIN;

    RedisLoginRouteResolver(DirectoryLoginRouteResolver directory,
                            @Qualifier("routingRedis") StringRedisTemplate redis, AccountShardDataSources shards,
                            Clock clock) {
        this.directory = directory;
        this.redis = redis;
        this.shards = shards;
        this.clock = clock;
    }

    @Override
    public Optional<Route> resolve(Identifier identifier) {
        if (identifier.type() != IdentifierType.EMAIL) return directory.resolve(identifier);

        boolean trial = !answering;
        if (trial && (clock.instant().isBefore(retryAt) || !trying.compareAndSet(false, true))) {
            return directory.resolve(identifier);
        }
        String key = EMAIL + identifier.value();
        String saved;
        try {
            saved = redis.opsForValue().get(key);
            answering = true;
        } catch (DataAccessException failure) {
            stopUsingRedis(failure);
            return directory.resolve(identifier); // Without a second wait to save the route.
        } finally {
            if (trial) trying.set(false);
        }

        Optional<Route> route = parse(saved);
        if (route.isPresent()) return route;
        // An email without a placed account is not saved, so it can sign in as soon as it is registered.
        route = directory.resolve(identifier);
        route.ifPresent(found -> save(key, found));
        return route;
    }

    /** A saved route can name the shard that an account has left. The directory always names the current one. */
    @Override
    public Optional<Route> resolveAfterRejection(Identifier identifier, Route rejected) {
        if (identifier.type() != IdentifierType.EMAIL) return Optional.empty();

        Optional<Route> current = directory.resolve(identifier).filter(route -> !route.equals(rejected));
        if (answering) current.ifPresent(route -> save(EMAIL + identifier.value(), route));
        return current;
    }

    /** Deletes the saved route of an email whose account has moved. A Redis failure is only logged. */
    void forget(String email) {
        try {
            redis.delete(EMAIL + email);
        } catch (DataAccessException failure) {
            stopUsingRedis(failure);
        }
    }

    private void save(String key, Route route) {
        try {
            redis.opsForValue().set(key, route.accountId() + "|" + route.destinationRef(), ROUTE_LIFETIME);
        } catch (DataAccessException failure) {
            stopUsingRedis(failure);
        }
    }

    private Optional<Route> parse(String saved) {
        if (saved == null) return Optional.empty();
        String[] parts = saved.split("\\|", -1);
        if (parts.length != 2 || !shards.byDestination().containsKey(parts[1])) return Optional.empty();
        try {
            return Optional.of(new Route(UUID.fromString(parts[0]), parts[1]));
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private void stopUsingRedis(DataAccessException failure) {
        retryAt = clock.instant().plus(RETRY_AFTER);
        answering = false;
        // The type only. The message is not needed and the email must stay out of the log.
        log.warn("Email routing cache is unavailable ({}). Using the directory", failure.getClass().getSimpleName());
    }
}
