package io.railguard.service.support;

import io.railguard.service.config.RailguardProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** The service's real defaults ({@code application.yml}), and variants of them for tests. */
public final class TestProperties {

    private TestProperties() {}

    /** {@code railguard.*} bound from the service's {@code application.yml}, exactly as Spring binds it. */
    public static RailguardProperties defaults() {
        try {
            List<PropertySource<?>> sources = new YamlPropertySourceLoader().load("application",
                    new ClassPathResource("application.yml"));
            return new Binder(ConfigurationPropertySources.from(sources)).bind("railguard", RailguardProperties.class)
                    .get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static RailguardProperties withResolver(RailguardProperties p, String type, double checksPerIntent) {
        RailguardProperties.Resolver r = p.resolver();
        return new RailguardProperties(p.seed(), p.zoneOffset(), p.psps(), p.banks(), p.amountBands(), p.limits(),
                p.peakWindows(), p.routing(), p.detector(),
                new RailguardProperties.Resolver(type, checksPerIntent, r.tick(), r.statusTimeout()), p.cascade(),
                p.rebuildWindow());
    }

    public static RailguardProperties withBanks(RailguardProperties p, List<RailguardProperties.Bank> banks) {
        return new RailguardProperties(p.seed(), p.zoneOffset(), p.psps(), banks, p.amountBands(), p.limits(),
                p.peakWindows(), p.routing(), p.detector(), p.resolver(), p.cascade(), p.rebuildWindow());
    }

    public static RailguardProperties withRouting(RailguardProperties p, String policy, boolean eliminate) {
        return new RailguardProperties(p.seed(), p.zoneOffset(), p.psps(), p.banks(), p.amountBands(), p.limits(),
                p.peakWindows(), new RailguardProperties.Routing(policy, p.routing().kappa(), eliminate),
                p.detector(), p.resolver(), p.cascade(), p.rebuildWindow());
    }

    public static RailguardProperties withMinDelay(RailguardProperties p, Duration minDelay) {
        RailguardProperties.Limits l = p.limits();
        return new RailguardProperties(p.seed(), p.zoneOffset(), p.psps(), p.banks(), p.amountBands(),
                new RailguardProperties.Limits(minDelay, l.maxChecksPerAttempt(), l.window(), l.tokenRateFraction(),
                        l.burstSeconds(), l.peakNonCustomerFraction()),
                p.peakWindows(), p.routing(), p.detector(), p.resolver(), p.cascade(), p.rebuildWindow());
    }
}
