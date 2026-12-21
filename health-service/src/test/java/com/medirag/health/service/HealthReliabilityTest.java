package com.medirag.health.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.health.dto.AiMealResult;
import com.medirag.health.entity.*;
import com.medirag.health.repository.*;
import com.medirag.health.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class HealthReliabilityTest {
    private final HealthProfileRepository profiles=mock(HealthProfileRepository.class);
    private final SleepLogRepository sleeps=mock(SleepLogRepository.class);
    private final MealPlanRepository meals=mock(MealPlanRepository.class);
    private final OpenAIService provider=mock(OpenAIService.class);
    private final JwtUtil jwt=mock(JwtUtil.class);
    private final TransactionTemplate tx=mock(TransactionTemplate.class);
    private boolean inTransaction=false;

    private HealthService service() {
        when(jwt.extractUserId("fixture")).thenReturn(3L);
        when(tx.execute(any())).thenAnswer(call -> {
            inTransaction=true;
            try { return ((TransactionCallback<?>)call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()); }
            finally { inTransaction=false; }
        });
        doAnswer(call -> {
            inTransaction=true;
            try { ((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>)call.getArgument(0)).accept(new SimpleTransactionStatus()); }
            finally { inTransaction=false; }
            return null;
        }).when(tx).executeWithoutResult(any());
        return new HealthService(profiles,sleeps,meals,jwt,provider,new ObjectMapper(),mock(JdbcTemplate.class),tx);
    }

    @Test void generationIsOutsideTransactionAndCannotCommitAfterProfileDeletion() {
        var svc=service();
        var profile=HealthProfile.builder().id(4L).userId(3L).build();
        when(profiles.findByUserId(3L)).thenReturn(Optional.of(profile));
        when(provider.generateMealPlan(profile)).thenAnswer(call -> {
            assertFalse(inTransaction);
            when(profiles.findByUserId(3L)).thenReturn(Optional.empty());
            return AiMealResult.builder().aiGenerated(true).mealsJson("{\"meals\":{\"breakfast\":{},\"lunch\":{},\"dinner\":{},\"snacks\":{}}}").build();
        });
        assertEquals(409,assertThrows(ResponseStatusException.class,()->svc.generateMealPlan("Bearer fixture")).getStatusCode().value());
        verify(meals,never()).save(any());
    }

    @Test void concurrentGenerationDoesNotInvokeModel() {
        var svc=service();
        var profile=HealthProfile.builder().id(4L).userId(3L).generationToken("in-flight")
                .generationStartedAt(LocalDateTime.now()).build();
        when(profiles.findByUserId(3L)).thenReturn(Optional.of(profile));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->svc.generateMealPlan("Bearer fixture")).getStatusCode().value());
        verifyNoInteractions(provider,meals);
    }

    @Test void mealListUsesOwnerAndBoundedPage() {
        var svc=service();
        when(meals.findByUserIdOrderByDateDescIdDesc(eq(3L),any())).thenReturn(List.of());
        assertTrue(svc.getMealPlans("Bearer fixture",1,20).isEmpty());
        verify(meals).findByUserIdOrderByDateDescIdDesc(3L,org.springframework.data.domain.PageRequest.of(1,20));
        assertEquals(400,assertThrows(ResponseStatusException.class,()->svc.getMealPlans("Bearer fixture",0,1000)).getStatusCode().value());
    }
}
