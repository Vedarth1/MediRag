package gateway.medirag.gateway.filter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

@Component
public class JwtAuthFilter implements GlobalFilter, Ordered {

    private final ReactiveStringRedisTemplate redisTemplate;

    private final SecretKey key;

    public JwtAuthFilter(ReactiveStringRedisTemplate redisTemplate, @Value("${jwt.secret}") String secret) {
        this.redisTemplate = redisTemplate;
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    // These paths are public — no JWT required
    private static final List<String> PUBLIC_PATHS = List.of(
        "/api/auth/health",
        "/api/appointments/doctors",
        "/api/mental-health/resources",
        "/api/mental-health/health",
        "/api/appointments/health",
        "/api/health/health",
        "/api/diagnostics/health",
        "/actuator/health"
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        // Skip JWT check for public paths
        var request = exchange.getRequest().mutate().headers(headers -> {
            headers.remove("X-User-Id");
            headers.remove("X-User-Email");
            headers.remove("X-User-Role");
            headers.remove("Forwarded");
            headers.keySet().removeIf(name -> name.toLowerCase(java.util.Locale.ROOT).startsWith("x-forwarded-"));
        }).build();
        if (isPublicPath(path, request.getMethod())) {
            return chain.filter(exchange.mutate().request(request).build());
        }

        String authHeader = exchange.getRequest()
                .getHeaders()
                .getFirst("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        String token = authHeader.substring(7);

        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            if (claims.getExpiration().before(new Date())) {
                exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                return exchange.getResponse().setComplete();
            }

            // Inject user info as headers for downstream services
            // Services read X-User-Id and X-User-Role instead of parsing JWT
            ServerHttpRequest mutatedRequest = request.mutate()
                    .header("X-User-Id",    claims.get("userId", Long.class).toString())
                    .build();

            String sessionId = claims.getId();
            if (sessionId == null) {
                return unauthorized(exchange);
            }
            return redisTemplate.opsForValue().get("jwt:" + claims.getSubject())
                    .map(sessionId::equals)
                    .defaultIfEmpty(false)
                    .onErrorReturn(false)
                    .flatMap(active -> active
                            ? chain.filter(exchange.mutate().request(mutatedRequest).build())
                            : unauthorized(exchange));

        } catch (Exception e) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }
    }

    @Override
    public int getOrder() {
        return -1; // Run before all other filters for custom JwtAuthFilter runs
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        return exchange.getResponse().setComplete();
    }

    private boolean isPublicPath(String path, HttpMethod method) {
        if (HttpMethod.POST.equals(method)) {
            return path.equals("/api/auth/register") || path.equals("/api/auth/login");
        }
        return HttpMethod.GET.equals(method) && (PUBLIC_PATHS.contains(path)
                || path.matches("/api/appointments/slots/\\d+"));
    }
}