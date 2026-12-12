package com.banco.api_gateway.upstream;

import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Map;

/**
 * Elige un cliente HTTP con timeouts propios segun el id de la ruta resuelta
 * por el gateway. El id lo publica HandlerFunctionAutoConfiguration antes de
 * invocar el handler, asi que esta disponible incluso con predicados compuestos.
 */
public class RouteAwareProxyExchange implements ProxyExchange {

    private final Map<String, ProxyExchange> routes;
    private final ProxyExchange fallback;

    public RouteAwareProxyExchange(Map<String, ProxyExchange> routes, ProxyExchange fallback) {
        this.routes = Map.copyOf(routes);
        this.fallback = fallback;
    }

    @Override
    public ServerResponse exchange(Request request) {
        String routeId = MvcUtils.getAttribute(request.getServerRequest(), MvcUtils.GATEWAY_ROUTE_ID_ATTR);
        ProxyExchange delegate = routeId == null ? null : routes.get(routeId);
        return (delegate == null ? fallback : delegate).exchange(request);
    }
}
