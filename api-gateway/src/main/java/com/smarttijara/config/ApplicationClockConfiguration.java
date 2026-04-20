package com.smarttijara.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ApplicationClockConfiguration {

    @Bean
    Clock gatewayClock() {
        return Clock.systemUTC();
    }
}
