package gateway.medirag.gateway.filter;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class RequestTelemetryFilter implements GlobalFilter, Ordered {
    private static final Logger LOG = LoggerFactory.getLogger(RequestTelemetryFilter.class);
    @Override public int getOrder() { return -10; }
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String requestId = UUID.randomUUID().toString();
        long start = System.nanoTime();
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route == null ? "unknown" : route.getId();
        exchange.getResponse().getHeaders().set("X-Request-Id", requestId);
        var request = exchange.getRequest().mutate().headers(h -> h.set("X-Request-Id", requestId)).build();
        return chain.filter(exchange.mutate().request(request).build()).doFinally(signal -> {
            var status = exchange.getResponse().getStatusCode();
            LOG.atInfo().addKeyValue("requestId", requestId).addKeyValue("route", routeId)
                    .addKeyValue("status", status == null ? "unknown" : status.value())
                    .addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
                    .log("api_request");
        });
    }
}
