package com.roomscanner.pp.account;

import java.time.Duration;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The shared cache Redis. Routes can be evicted at any time, because the directory still has them. */
@Configuration(proxyBeanMethods = false)
class EmailRoutingConfiguration {
    // Short, because a sign-in waits this long before it falls back to the directory.
    private static final Duration REDIS_TIMEOUT = Duration.ofMillis(500);

    @Bean
    LettuceConnectionFactory routingRedisConnection(
            @Value("${account.routing.redis.host}") String host,
            @Value("${account.routing.redis.port}") int port,
            @Value("${account.routing.redis.password}") String password) {
        var server = new RedisStandaloneConfiguration(host, port);
        if (!password.isBlank()) server.setPassword(password);
        var client = LettuceClientConfiguration.builder()
                .commandTimeout(REDIS_TIMEOUT)
                .clientOptions(ClientOptions.builder()
                        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                        .socketOptions(SocketOptions.builder().connectTimeout(REDIS_TIMEOUT).build())
                        .build())
                .build();
        return new LettuceConnectionFactory(server, client);
    }

    @Bean
    StringRedisTemplate routingRedis(@Qualifier("routingRedisConnection") RedisConnectionFactory connection) {
        return new StringRedisTemplate(connection);
    }
}
