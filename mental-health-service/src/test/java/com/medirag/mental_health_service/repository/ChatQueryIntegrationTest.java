package com.medirag.mental_health_service.repository;

import com.medirag.mental_health_service.entity.*;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.data.domain.PageRequest;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties="spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named="MEDIRAG_DB_REVIEW_TEST",matches="true")
class ChatQueryIntegrationTest {
    @Autowired EntityManager em;
    @Autowired ChatSessionRepository sessions;
    @Autowired ChatMessageRepository messages;

    @Test void summaryCountsMessagesInOneStatementAndFiltersOwner() {
        var first=ChatSession.builder().userId(101L).title("Fixture").build();
        var second=ChatSession.builder().userId(101L).title("Fixture 2").build();
        var foreign=ChatSession.builder().userId(102L).title("Other fixture").build();
        em.persist(first);em.persist(second);em.persist(foreign);
        for(int i=0;i<3;i++) em.persist(ChatMessage.builder().session(first).role("user").content("Synthetic").build());
        em.persist(ChatMessage.builder().session(foreign).role("user").content("Synthetic").build());
        em.flush();em.clear();
        var stats=em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();stats.clear();
        var summaries=sessions.findSummaries(101L,PageRequest.of(0,10));
        assertEquals(2,summaries.size());
        assertEquals(3,summaries.stream().mapToLong(ChatSessionRepository.SessionSummary::getMessageCount).sum());
        assertEquals(1,stats.getPrepareStatementCount());
        assertTrue(messages.findOwnedMessages(first.getId(),102L,PageRequest.of(0,10)).isEmpty());
    }
}
