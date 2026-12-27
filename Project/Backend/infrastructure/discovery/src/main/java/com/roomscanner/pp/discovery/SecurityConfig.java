package com.roomscanner.pp.discovery;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;

/** BE-U06: the registry and the dashboard ask for a username and password; only the health check is open. */
@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health/**").permitAll() // the container HEALTHCHECK has no login
                        .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults())
                // Eureka clients POST, PUT and DELETE without a CSRF token; they send Basic credentials instead.
                .csrf(csrf -> csrf.ignoringRequestMatchers("/eureka/**"))
                .build();
    }

    /** The single registry login. Empty or blank values stop start-up, so a missing .env value never opens the registry. */
    @Bean
    UserDetailsService eurekaUser(@Value("${pp.discovery.username}") String username,
                                  @Value("${pp.discovery.password}") String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new IllegalStateException("EUREKA_USERNAME and EUREKA_PASSWORD must both be set and not blank (BE-U06)");
        }
        return new InMemoryUserDetailsManager(User.withUsername(username)
                .password(PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(password))
                .roles("EUREKA")
                .build());
    }
}
