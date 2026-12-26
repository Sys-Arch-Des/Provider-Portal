package com.roomscanner.pp.account;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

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
 */
@Primary
@Component
final class RedisLoginRouteResolver implements LoginRouteResolver {
    /** The longest time a changed email or shard can keep an old route. */
    static final Duration ROUTE_LIFETIME = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(RedisLoginRouteResolver.class);
    private static final String EMAIL = "pp:route:email:";

    private final DirectoryLoginRouteResolver directory;
    private final StringRedisTemplate redis;
    private final AccountShardDataSources shards;

    RedisLoginRouteResolver(DirectoryLoginRouteResolver directory,
                            @Qualifier("routingRedis") StringRedisTemplate redis, AccountShardDataSources shards) {
        this.directory = directory;
        this.redis = redis;
        this.shards = shards;
    }

    @Override
    public Optional<Route> resolve(Identifier identifier) {
        if (identifier.type() != IdentifierType.EMAIL) return directory.resolve(identifier);

        String key = EMAIL + identifier.value();
        String saved;
        try {
            saved = redis.opsForValue().get(key);
        } catch (DataAccessException failure) {
            logUnavailable(failure);
            return directory.resolve(identifier); // Without a second wait to save the route.
        }

        Optional<Route> route = parse(saved);
        if (route.isPresent()) return route;
        // An email without a placed account is not saved, so it can sign in as soon as it is registered.
        route = directory.resolve(identifier);
        route.ifPresent(found -> save(key, found));
        return route;
    }

    private void save(String key, Route route) {
        try {
            redis.opsForValue().set(key, route.accountId() + "|" + route.destinationRef(), ROUTE_LIFETIME);
        } catch (DataAccessException failure) {
            logUnavailable(failure);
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

    private static void logUnavailable(DataAccessException failure) {
        // The type only. The message is not needed and the email must stay out of the log.
        log.warn("Email routing cache is unavailable ({}). Using the directory", failure.getClass().getSimpleName());
    }
}
