package com.roomscanner.pp.account;

import java.time.Clock;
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

@Configuration(proxyBeanMethods = false)
class AccountSessionConfiguration {
    private static final Duration REDIS_TIMEOUT = Duration.ofMillis(300);

    @Bean
    Clock accountClock() {
        return Clock.systemUTC();
    }

    // Named beans keep the revocation store separate from any other Redis the service connects to.
    @Bean
    LettuceConnectionFactory revocationRedisConnection(
            @Value("${account.session.revocation-redis.host}") String host,
            @Value("${account.session.revocation-redis.port}") int port,
            @Value("${account.session.revocation-redis.password}") String password) {
        var server = new RedisStandaloneConfiguration(host, port);
        if (!password.isBlank()) server.setPassword(password);
        // Fail fast, because a refresh waits for this store while it holds its session row.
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
    StringRedisTemplate revocationRedis(@Qualifier("revocationRedisConnection") RedisConnectionFactory connection) {
        return new StringRedisTemplate(connection);
    }
}
