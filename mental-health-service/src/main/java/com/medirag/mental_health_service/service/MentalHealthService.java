package com.medirag.mental_health_service.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.mental_health_service.dto.*;
import com.medirag.mental_health_service.entity.*;
import com.medirag.mental_health_service.repository.*;
import com.medirag.mental_health_service.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class MentalHealthService {

    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;
    private final ResourceRepository resourceRepository;
    private final OpenAIChatService openAIChatService;
    private final JwtUtil jwtUtil;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final org.springframework.transaction.support.TransactionTemplate transaction;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Value("${chat.max-active-inferences:2}")
    private int maxActiveInferences = 2;
    private static final java.time.Duration CLAIM_TIMEOUT = java.time.Duration.ofMinutes(2);
    private static final String RESOURCE_CACHE = "mental:resources:v2:default";

    @Value("${cache.resources-ttl-minutes:60}")
    private long resourcesTtlMinutes;

    // ── Chat Session ────────────────────────────────────────────────────────

    @Transactional
    public ChatSessionResponse startSession(String firstMessage, String authHeader) {
        Long userId = extractUserId(authHeader);

        // Title = first 50 chars of the opening message
        String title = firstMessage.length() > 50
                ? firstMessage.substring(0, 50) + "..."
                : firstMessage;

        ChatSession session = ChatSession.builder()
                .userId(userId)
                .title(title)
                .build();

        ChatSession saved = sessionRepository.save(session);
        return ChatSessionResponse.builder().id(saved.getId()).title(saved.getTitle()).isActive(saved.getIsActive())
                .createdAt(saved.getCreatedAt()).lastMessageAt(saved.getLastMessageAt()).messageCount(0).build();
    }

    // ── Send Message and Get AI Reply ───────────────────────────────────────

    public ChatReply sendMessage(Long sessionId, String userMessage, String authHeader) {
        Long userId = extractUserId(authHeader);
        String token = java.util.UUID.randomUUID().toString();
        Context context = transaction.execute(status -> {
            jdbc.query("select pg_advisory_xact_lock(hashtextextended('medirag-mental:' || cast(? as text), 0))",rs -> null,userId);
            ChatSession session = lockSession(sessionId, userId);
            if (!session.getIsActive()) throw conflict("This chat session has been closed");
            LocalDateTime now = LocalDateTime.now();
            if (session.getActiveRequestToken() != null && session.getActiveRequestSince() != null
                    && session.getActiveRequestSince().isAfter(now.minus(CLAIM_TIMEOUT))) {
                throw conflict("Chat session already processing a message");
            }
            if (sessionRepository.countByUserIdAndActiveRequestSinceAfter(userId,now.minus(CLAIM_TIMEOUT)) >= maxActiveInferences)
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"Chat inference concurrency limit");
            session.setActiveRequestToken(token);
            session.setActiveRequestSince(now);
            List<ChatMessage> history = new java.util.ArrayList<>(messageRepository.findTop12BySessionIdOrderBySentAtDescIdDesc(sessionId));
            java.util.Collections.reverse(history);
            return new Context(history, messageRepository.countBySessionId(sessionId));
        });

        boolean committed = false;
        try {
            // Provider latency must never hold a database transaction or row lock.
            String aiReply = openAIChatService.chat(context.history(), userMessage);
            ChatReply result = transaction.execute(status -> {
                ChatSession session = lockSession(sessionId, userId);
                if (!token.equals(session.getActiveRequestToken())) throw conflict("Chat request expired");
                ChatMessage user = messageRepository.save(ChatMessage.builder().session(session)
                        .role("user").content(userMessage).build());
                ChatMessage assistant = messageRepository.save(ChatMessage.builder().session(session)
                        .role("assistant").content(aiReply).build());
                session.setLastMessageAt(LocalDateTime.now());
                session.setActiveRequestToken(null);
                session.setActiveRequestSince(null);
                return ChatReply.builder().sessionId(sessionId).userMessage(toMessageResponse(user))
                        .assistantReply(toMessageResponse(assistant)).totalMessages(Math.toIntExact(context.count()+2)).build();
            });
            committed = true;
            return result;
        } finally {
            if (!committed) {
                try {
                    transaction.executeWithoutResult(status -> sessionRepository.findOwnedForUpdate(sessionId,userId)
                            .filter(s -> token.equals(s.getActiveRequestToken())).ifPresent(s -> {
                                s.setActiveRequestToken(null);
                                s.setActiveRequestSince(null);
                            }));
                } catch (RuntimeException ex) {
                    log.warn("Chat claim cleanup failed; lease provides recovery");
                }
            }
        }
    }

    private record Context(List<ChatMessage> history, long count) {}

    private ChatSession lockSession(Long id, Long owner) {
        return sessionRepository.findOwnedForUpdate(id,owner)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
    }

    private org.springframework.web.server.ResponseStatusException conflict(String reason) {
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, reason);
    }

    @Transactional
    public void deleteSession(Long sessionId, String authHeader) {
        Long owner = extractUserId(authHeader);
        lockSession(sessionId,owner);
        messageRepository.deleteForSession(sessionId);
        sessionRepository.deleteOwned(sessionId,owner);
    }

    @Transactional(readOnly = true)
    public List<ChatSessionResponse> getMySessions(String authHeader, int page, int size) {
        return sessionRepository.findSummaries(extractUserId(authHeader), pageRequest(page,size)).stream()
                .map(s -> ChatSessionResponse.builder().id(s.getId()).title(s.getTitle()).isActive(s.getIsActive())
                        .createdAt(s.getCreatedAt()).lastMessageAt(s.getLastMessageAt())
                        .messageCount(Math.toIntExact(s.getMessageCount())).build()).toList();
    }

    @Transactional(readOnly = true)
    public List<ChatMessageResponse> getSessionMessages(Long sessionId, String authHeader, int page, int size) {
        Long owner = extractUserId(authHeader);
        sessionRepository.findByIdAndUserId(sessionId,owner)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        return messageRepository.findOwnedMessages(sessionId,owner,pageRequest(page,size)).stream()
                .map(this::toMessageResponse).toList();
    }

    private org.springframework.data.domain.PageRequest pageRequest(int page,int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        return org.springframework.data.domain.PageRequest.of(page,size);
    }

    // ── Relaxation Resources with Redis Cache ───────────────────────────────

    public List<ResourceResponse> getResources(String category, int page, int size) {
        var paging = pageRequest(page,size).withSort(org.springframework.data.domain.Sort.by("id"));
        boolean cacheable = category == null && page == 0 && size == 50;
        if (cacheable) {
            try {
                String cached = redisTemplate.opsForValue().get(RESOURCE_CACHE);
                if (cached != null) return objectMapper.readValue(cached,
                        objectMapper.getTypeFactory().constructCollectionType(List.class,ResourceResponse.class));
            } catch (Exception ignored) { /* Public data can always be read from PostgreSQL. */ }
        }
        List<Resource> resources = category == null ? resourceRepository.findAllByOrderByIdAsc(paging)
                : resourceRepository.findByCategory(category.toLowerCase(java.util.Locale.ROOT),paging);
        List<ResourceResponse> response = resources.stream().map(this::toResourceResponse).toList();
        if (cacheable) {
            try { redisTemplate.opsForValue().set(RESOURCE_CACHE,objectMapper.writeValueAsString(response),
                    resourcesTtlMinutes,TimeUnit.MINUTES); } catch (Exception ignored) {}
        }
        return response;
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private Long extractUserId(String authHeader) {
        return jwtUtil.extractUserId(authHeader.replace("Bearer ", ""));
    }

    private ChatMessageResponse toMessageResponse(ChatMessage m) {
        return ChatMessageResponse.builder()
                .id(m.getId())
                .role(m.getRole())
                .content(m.getContent())
                .sentAt(m.getSentAt())
                .build();
    }

    private ResourceResponse toResourceResponse(Resource r) {
        return ResourceResponse.builder()
                .id(r.getId())
                .title(r.getTitle())
                .type(r.getType().name())
                .content(r.getContent())
                .category(r.getCategory())
                .durationMinutes(r.getDurationMinutes())
                .build();
    }
}
