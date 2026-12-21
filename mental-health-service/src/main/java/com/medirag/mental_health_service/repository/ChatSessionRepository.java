package com.medirag.mental_health_service.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.medirag.mental_health_service.entity.ChatSession;
import java.util.List;
import java.util.Optional;

public interface ChatSessionRepository extends JpaRepository<ChatSession, Long> {
    interface SessionSummary {
        Long getId();
        String getTitle();
        Boolean getIsActive();
        java.time.LocalDateTime getCreatedAt();
        java.time.LocalDateTime getLastMessageAt();
        long getMessageCount();
    }

    @org.springframework.data.jpa.repository.Query("""
        select s.id as id, s.title as title, s.isActive as isActive, s.createdAt as createdAt,
               s.lastMessageAt as lastMessageAt,
               (select count(m.id) from ChatMessage m where m.session.id = s.id) as messageCount
        from ChatSession s where s.userId = :owner order by s.lastMessageAt desc, s.id desc
        """)
    List<SessionSummary> findSummaries(@org.springframework.data.repository.query.Param("owner") Long owner,
                                      org.springframework.data.domain.Pageable pageable);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from ChatSession s where s.id = :id and s.userId = :owner")
    int deleteOwned(@org.springframework.data.repository.query.Param("id") Long id,
                    @org.springframework.data.repository.query.Param("owner") Long owner);
    Optional<ChatSession> findByIdAndUserId(Long id, Long userId);
    long countByUserIdAndActiveRequestSinceAfter(Long userId,java.time.LocalDateTime cutoff);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from ChatSession s where s.id = :id and s.userId = :userId")
    Optional<ChatSession> findOwnedForUpdate(@org.springframework.data.repository.query.Param("id") Long id,
            @org.springframework.data.repository.query.Param("userId") Long userId);
}
