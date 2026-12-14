package com.coditas.visitortracker.support;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Test doubles and switches shared by every DB-backed test (so they all share ONE cached Spring context). */
@TestConfiguration
public class TestInfraConfig {

    @Bean @Primary
    public MutableClock testClock() { return new MutableClock(); }

    @Bean @Primary
    public FakeEmailSender fakeEmailSender() { return new FakeEmailSender(); }

    @Bean
    public TestEventLog testEventLog() { return new TestEventLog(); }

    /** Cost 4 instead of 12: the tests hash dozens of passwords. */
    @Bean @Primary
    public PasswordEncoder testPasswordEncoder() { return new BCryptPasswordEncoder(4); }

    /** No @Scheduled jobs (reconcile, outbox poll, end-of-day closer, heartbeat) may run behind a test's back. */
    @Bean
    public static BeanFactoryPostProcessor disableScheduledJobs() {
        return bf -> {
            String name = "org.springframework.context.annotation.internalScheduledAnnotationProcessor";
            if (bf instanceof BeanDefinitionRegistry r && r.containsBeanDefinition(name)) r.removeBeanDefinition(name);
        };
    }

    /** Start every run from an empty database. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public ApplicationRunner truncateAtStartup(JdbcClient jdbc) {
        return args -> TestDatabase.truncateAll(jdbc);
    }
}
