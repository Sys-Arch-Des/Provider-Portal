package com.roomscanner.pp.account;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AccountSessionConfiguration {

    @Bean
    Clock accountClock() {
        return Clock.systemUTC();
    }
}
