package io.railguard.service.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.railguard.core.time.Clock;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.engine.VirtualThreadWaker;
import io.railguard.service.engine.Waker;
import io.railguard.service.metrics.RouterMetrics;
import io.railguard.service.status.HttpPspStatusClient;
import io.railguard.service.status.PspStatusClient;
import io.railguard.service.store.JdbcRouterStore;
import io.railguard.service.store.RouterStore;
import java.net.URI;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Builds the live router from {@link RailguardProperties} and rebuilds its state before it serves. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RailguardProperties.class)
class RouterConfiguration {

    @Bean
    RouterStore routerStore(JdbcClient jdbc, PlatformTransactionManager transactions, JsonMapper json) {
        return new JdbcRouterStore(jdbc, new TransactionTemplate(transactions), json);
    }

    @Bean
    Waker waker(Clock clock) {
        return new VirtualThreadWaker(clock);
    }

    /** Status-API calls run off the router's lock, one virtual thread each. */
    @Bean(destroyMethod = "shutdownNow")
    Executor statusCheckExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    PspStatusClient pspStatusClient(RailguardProperties props) {
        Map<String, URI> urls = new HashMap<>();
        for (RailguardProperties.Psp p : props.psps()) {
            if (p.statusUrl() != null) {
                urls.put(p.id(), p.statusUrl());
            }
        }
        return new HttpPspStatusClient(urls, props.resolver().statusTimeout());
    }

    @Bean
    RouterMetrics routerMetrics(MeterRegistry registry, RailguardProperties props) {
        return new RouterMetrics(registry, props.psps().stream().map(RailguardProperties.Psp::id).toList(),
                props.banks().stream().map(RailguardProperties.Bank::id).toList());
    }

    @Bean
    RouterEngine routerEngine(RailguardProperties props, RouterStore store, Clock clock, Waker waker,
            @Qualifier("statusCheckExecutor") Executor statusCheckExecutor,
            PspStatusClient statusClient, RouterMetrics metrics) {
        long seed = props.seed() != null ? props.seed() : new SecureRandom().nextLong();
        RouterEngine engine = new RouterEngine(props, store, clock, waker, statusCheckExecutor, statusClient, metrics,
                seed);
        engine.rebuild();
        return engine;
    }
}
