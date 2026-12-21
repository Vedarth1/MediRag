package com.medirag.mental_health_service.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.mental_health_service.entity.ChatMessage;
import com.medirag.mental_health_service.entity.ChatSession;
import com.medirag.mental_health_service.repository.*;
import com.medirag.mental_health_service.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.util.*;
import java.util.stream.IntStream;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class MentalContextTest {
    @Test void providerReceivesOnlyRecentChronologicalHistoryAndTotalCountRemainsCorrect() {
        var sessions = mock(ChatSessionRepository.class);
        var messages = mock(ChatMessageRepository.class);
        var provider = mock(OpenAIChatService.class);
        var jwt = mock(JwtUtil.class);
        when(jwt.extractUserId("synthetic")).thenReturn(1L);
        var session = ChatSession.builder().id(2L).userId(1L).title("Synthetic title").isActive(true).build();
        when(sessions.findOwnedForUpdate(2L,1L)).thenReturn(Optional.of(session));
        List<ChatMessage> descending = IntStream.rangeClosed(1,12).mapToObj(i -> ChatMessage.builder().id((long)(13-i)).role("user").content("Synthetic message "+i).build()).toList();
        when(messages.findTop12BySessionIdOrderBySentAtDescIdDesc(2L)).thenReturn(descending);
        when(messages.countBySessionId(2L)).thenReturn(120L);
        when(messages.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(provider.chat(anyList(),eq("Synthetic new query"))).thenAnswer(inv -> {
            List<ChatMessage> history=inv.getArgument(0);
            assertEquals(12,history.size()); assertEquals(1L,history.getFirst().getId()); assertEquals(12L,history.getLast().getId());
            return "Synthetic reply";
        });
        var service = new MentalHealthService(sessions,messages,mock(ResourceRepository.class),provider,jwt,mock(StringRedisTemplate.class),new ObjectMapper(),transactions(),mock(org.springframework.jdbc.core.JdbcTemplate.class));
        var response=service.sendMessage(2L,"Synthetic new query","Bearer synthetic");
        assertEquals(122,response.getTotalMessages());
        verify(messages,never()).findOwnedMessages(anyLong(),anyLong(),any());
    }
    @Test void anActiveClaimRejectsDuplicateProviderWork() {
        var sessions = mock(ChatSessionRepository.class);
        var messages = mock(ChatMessageRepository.class);
        var provider = mock(OpenAIChatService.class);
        var jwt = mock(JwtUtil.class);
        when(jwt.extractUserId("synthetic")).thenReturn(1L);
        var session = ChatSession.builder().id(2L).userId(1L).isActive(true)
                .activeRequestToken("active").activeRequestSince(java.time.LocalDateTime.now()).build();
        when(sessions.findOwnedForUpdate(2L,1L)).thenReturn(Optional.of(session));
        var service = new MentalHealthService(sessions,messages,mock(ResourceRepository.class),provider,jwt,
                mock(StringRedisTemplate.class),new ObjectMapper(),transactions(),mock(org.springframework.jdbc.core.JdbcTemplate.class));
        assertEquals(409,assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.sendMessage(2L,"Synthetic","Bearer synthetic")).getStatusCode().value());
        verifyNoInteractions(provider,messages);
    }

    @Test void aDeletedOrReclaimedSessionCannotPersistLateProviderOutput() {
        var sessions=mock(ChatSessionRepository.class);
        var messages=mock(ChatMessageRepository.class);
        var provider=mock(OpenAIChatService.class);
        var jwt=mock(JwtUtil.class);
        when(jwt.extractUserId("synthetic")).thenReturn(1L);
        var session=ChatSession.builder().id(2L).userId(1L).isActive(true).build();
        when(sessions.findOwnedForUpdate(2L,1L)).thenReturn(Optional.of(session));
        when(provider.chat(anyList(),anyString())).thenAnswer(call -> {
            session.setActiveRequestToken("newer");
            return "Synthetic late response";
        });
        var service=new MentalHealthService(sessions,messages,mock(ResourceRepository.class),provider,jwt,
                mock(StringRedisTemplate.class),new ObjectMapper(),transactions(),mock(org.springframework.jdbc.core.JdbcTemplate.class));
        assertEquals(409,assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.sendMessage(2L,"Synthetic","Bearer synthetic")).getStatusCode().value());
        verify(messages,never()).save(any());
        assertEquals("newer",session.getActiveRequestToken());
    }

    private org.springframework.transaction.support.TransactionTemplate transactions() {
        var tx=mock(org.springframework.transaction.support.TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call -> ((org.springframework.transaction.support.TransactionCallback<?>)call.getArgument(0))
                .doInTransaction(new org.springframework.transaction.support.SimpleTransactionStatus()));
        doAnswer(call -> { ((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>)call.getArgument(0))
                .accept(new org.springframework.transaction.support.SimpleTransactionStatus());return null;}).when(tx).executeWithoutResult(any());
        return tx;
    }
}
