package com.coditas.visitortracker.common;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {
    /** One injectable clock for everything, so time-based logic is testable. */
    @Bean
    public Clock clock() { return Clock.systemUTC(); }
}
