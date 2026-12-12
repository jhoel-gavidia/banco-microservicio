package com.banco.api_gateway.upstream;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Map;

/**
 * Timeouts del cliente que el gateway usa para llamar a cada upstream. Los
 * valores por ruta sobrescriben los globales; una ruta sin configuracion usa
 * los globales.
 */
@ConfigurationProperties(prefix = "gateway.upstream")
public record UpstreamClientProperties(
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        Map<String, Route> routes
) {

    public UpstreamClientProperties {
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            readTimeout = Duration.ofSeconds(10);
        }
        routes = routes == null ? Map.of() : Map.copyOf(routes);
    }

    public Route forRoute(String routeId) {
        Route route = routeId == null ? null : routes.get(routeId);
        if (route == null) {
            return new Route(connectTimeout, readTimeout);
        }
        return new Route(
                route.connectTimeout() == null ? connectTimeout : route.connectTimeout(),
                route.readTimeout() == null ? readTimeout : route.readTimeout()
        );
    }

    public record Route(Duration connectTimeout, Duration readTimeout) {
    }
}
