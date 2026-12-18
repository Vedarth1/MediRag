package gateway.medirag.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GatewaySecurityRegressionTest {
    private final JwtAuthFilter filter = new JwtAuthFilter(mock(ReactiveStringRedisTemplate.class),
            "synthetic-signing-secret-0123456789-abcdef");

    @Test void publicPrefixDoesNotAuthorizeMutation() {
        for (var request : new MockServerHttpRequest[]{MockServerHttpRequest.post("/api/appointments/doctors").build(),
                MockServerHttpRequest.delete("/api/appointments/slots/5").build(),
                MockServerHttpRequest.get("/api/auth/login/anything").build()}) {
            var exchange = MockServerWebExchange.from(request);
            filter.filter(exchange, ignored -> {fail("Unauthorized request reached chain"); return Mono.empty();}).block();
            assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        }
    }

    @Test void publicRequestClearsSpoofedIdentityHeaders() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/appointments/slots/5")
                .header("X-User-Id", "1").header("X-User-Role", "ADMIN").build());
        filter.filter(exchange, forwarded -> {
            assertNull(forwarded.getRequest().getHeaders().getFirst("X-User-Id"));
            assertNull(forwarded.getRequest().getHeaders().getFirst("X-User-Role"));
            return Mono.empty();
        }).block();
    }
}
