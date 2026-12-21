package com.medirag.mental_health_service.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import com.medirag.mental_health_service.entity.ChatMessage;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {
    @org.springframework.data.jpa.repository.Query("select m from ChatMessage m where m.session.id = :session and m.session.userId = :owner order by m.sentAt, m.id")
    List<ChatMessage> findOwnedMessages(@org.springframework.data.repository.query.Param("session") Long session,
                                       @org.springframework.data.repository.query.Param("owner") Long owner,
                                       org.springframework.data.domain.Pageable pageable);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from ChatMessage m where m.session.id = :session")
    int deleteForSession(@org.springframework.data.repository.query.Param("session") Long session);

    List<ChatMessage> findTop12BySessionIdOrderBySentAtDescIdDesc(Long sessionId);
    long countBySessionId(Long sessionId);
}