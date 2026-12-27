package com.roomscanner.pp.account;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;

@Configuration(proxyBeanMethods = false)
class AccountPasswords {
    static final int MAX_LENGTH = 256;

    @Bean
    PasswordEncoder accountPasswordEncoder() {
        // Keep existing registration hashes readable and new writes compatible with earlier releases.
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
