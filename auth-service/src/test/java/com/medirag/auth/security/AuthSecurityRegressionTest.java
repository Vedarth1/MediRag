package com.medirag.auth.security;

import com.medirag.auth.dto.RegisterRequest;
import com.medirag.auth.service.AuthService;
import com.medirag.auth.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthSecurityRegressionTest {
    private final JwtUtil jwt = new JwtUtil("synthetic-signing-secret-0123456789-abcdef", 60000);

    @Test void publicRegistrationRejectsPrivilegedRoles() {
        UserRepository users = mock(UserRepository.class);
        AuthService service = new AuthService(users, mock(PasswordEncoder.class), jwt, mock(StringRedisTemplate.class));
        for (String role : new String[]{"ADMIN", "DOCTOR", "admin"}) {
            RegisterRequest request = new RegisterRequest();
            request.setRole(role);
            request.setPassword("synthetic-password");
            assertThrows(AccessDeniedException.class, () -> service.register(request));
        }
        verifyNoInteractions(users);
    }

    @Test void separateTokensHaveDistinctSessionIdsAndRejectWrongSigningKey() {
        String one = jwt.generateToken("synthetic@example.test", "PATIENT", 7L);
        String two = jwt.generateToken("synthetic@example.test", "PATIENT", 7L);
        assertNotEquals(jwt.extractTokenId(one), jwt.extractTokenId(two));
        JwtUtil other = new JwtUtil("different-synthetic-signing-secret-123456789", 60000);
        assertFalse(other.isTokenValid(one));
    }

    @Test void revokedSessionCannotReachHandler() throws Exception {
        try {
            StringRedisTemplate redis = mock(StringRedisTemplate.class);
            ValueOperations<String,String> values = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            String token = jwt.generateToken("synthetic@example.test", "PATIENT", 7L);
            JwtAuthFilter filter = new JwtAuthFilter(jwt, redis);
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Authorization", "Bearer " + token);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertEquals(401, response.getStatus());
            assertNull(chain.getRequest());
            when(values.get("jwt:synthetic@example.test")).thenReturn(jwt.extractTokenId(token));
            response = new MockHttpServletResponse();
            chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertNotNull(chain.getRequest());
            assertEquals("synthetic@example.test", SecurityContextHolder.getContext().getAuthentication().getName());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
