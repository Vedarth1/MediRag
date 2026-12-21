package com.medirag.auth.service;

import com.medirag.auth.dto.AuthResponse;
import com.medirag.auth.dto.LoginRequest;
import com.medirag.auth.dto.RegisterRequest;
import com.medirag.auth.entity.User;
import com.medirag.auth.repository.UserRepository;
import com.medirag.auth.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.access.AccessDeniedException;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final DefaultRedisScript<Long> LOGIN_LIMIT_SCRIPT = new DefaultRedisScript<>(
            "local n=redis.call('INCR', KEYS[1]); if n==1 then redis.call('EXPIRE', KEYS[1], 60) end; return n",Long.class);
    private static final DefaultRedisScript<Long> LOGOUT_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0",Long.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final StringRedisTemplate redisTemplate;
    private final String dummyPasswordHash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12)
            .encode(java.util.UUID.randomUUID().toString());

    public AuthResponse register(RegisterRequest request) {
        validatePasswordLength(request.getPassword());

        if (!"PATIENT".equalsIgnoreCase(request.getRole())) {
            throw new AccessDeniedException("Privileged accounts require administrator provisioning");
        }

        // 1. Check if email already exists
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new RuntimeException("Email already registered");
        }

        // 2. Build and save the user (password is hashed here)
        User user = User.builder()
                .email(request.getEmail())
                .password(passwordEncoder.encode(request.getPassword()))
                .firstName(request.getFirstName())
                .lastName(request.getLastName())
                .role(User.Role.PATIENT)
                .build();

        User saved = userRepository.save(user);

        // 3. Issue JWT immediately after registration
        String token = jwtUtil.generateToken(saved.getEmail(), saved.getRole().name(), saved.getId());

        // 4. Store token in Redis (key = "jwt:<email>", TTL = 24h)
        redisTemplate.opsForValue().set(
                "jwt:" + saved.getEmail(),
                jwtUtil.extractTokenId(token),
                Duration.ofMillis(jwtUtil.getExpirationMs())
        );

        return AuthResponse.builder()
                .token(token)
                .email(saved.getEmail())
                .firstName(saved.getFirstName())
                .role(saved.getRole().name())
                .expiresIn(jwtUtil.getExpirationMs())
                .build();
    }

    public AuthResponse login(LoginRequest request) {
        validatePasswordLength(request.getPassword());
        String emailKey = loginRateKey(request.getEmail());
        Long attempts = redisTemplate.execute(LOGIN_LIMIT_SCRIPT, List.of("login-attempt:" + emailKey));
        if (attempts == null || attempts > 5) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
        }

        // 1. Find user by email
        User user = userRepository.findByEmail(request.getEmail()).orElse(null);
        String hash = user == null ? dummyPasswordHash : user.getPassword();
        boolean validPassword = passwordEncoder.matches(request.getPassword(), hash);
        if (!validPassword || user == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }

        // 3. Generate new JWT
        String token = jwtUtil.generateToken(user.getEmail(), user.getRole().name(), user.getId());

        // 4. Store/refresh in Redis
        redisTemplate.opsForValue().set(
                "jwt:" + user.getEmail(),
                jwtUtil.extractTokenId(token),
                Duration.ofMillis(jwtUtil.getExpirationMs())
        );

        return AuthResponse.builder()
                .token(token)
                .email(user.getEmail())
                .firstName(user.getFirstName())
                .role(user.getRole().name())
                .expiresIn(jwtUtil.getExpirationMs())
                .build();
    }

    private String loginRateKey(String email) {
        try {
            byte[] bytes = email.toLowerCase(java.util.Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void validatePasswordLength(String password) {
        if (password == null || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Invalid password length");
        }
    }

    public void logout(String token) {
        // Atomic compare-and-delete prevents a stale session from revoking a newer one.
        redisTemplate.execute(LOGOUT_SCRIPT, List.of("jwt:" + jwtUtil.extractEmail(token)),
                jwtUtil.extractTokenId(token));
    }
}
