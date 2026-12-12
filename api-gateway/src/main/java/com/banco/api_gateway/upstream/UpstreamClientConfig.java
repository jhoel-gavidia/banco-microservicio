package com.banco.api_gateway.upstream;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.Map;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(UpstreamClientProperties.class)
public class UpstreamClientConfig {

    @Bean
    @ConditionalOnMissingBean(ProxyExchange.class)
    ProxyExchange routeAwareProxyExchange(
            RestClient.Builder restClientBuilder,
            GatewayMvcProperties gatewayMvcProperties,
            UpstreamClientProperties properties
    ) {
        Map<String, ProxyExchange> routes = new HashMap<>();
        properties.routes().keySet().forEach(routeId -> routes.put(
                routeId,
                proxyExchange(restClientBuilder, gatewayMvcProperties, properties.forRoute(routeId))
        ));
        ProxyExchange fallback = proxyExchange(
                restClientBuilder,
                gatewayMvcProperties,
                new UpstreamClientProperties.Route(properties.connectTimeout(), properties.readTimeout())
        );
        return new RouteAwareProxyExchange(routes, fallback);
    }

    private ProxyExchange proxyExchange(
            RestClient.Builder restClientBuilder,
            GatewayMvcProperties gatewayMvcProperties,
            UpstreamClientProperties.Route timeouts
    ) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(timeouts.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeouts.readTimeout());
        RestClient restClient = restClientBuilder.clone()
                .requestFactory(requestFactory)
                .build();
        return new RestClientProxyExchange(restClient, gatewayMvcProperties);
    }
}
