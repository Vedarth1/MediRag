package com.medirag.mental_health_service.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import com.medirag.mental_health_service.entity.ChatSession;
import java.util.List;
import java.util.Optional;

public interface ChatSessionRepository extends JpaRepository<ChatSession, Long> {
    List<ChatSession> findByUserIdOrderByLastMessageAtDesc(Long userId);
    Optional<ChatSession> findByIdAndUserId(Long id, Long userId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from ChatSession s where s.id = :id and s.userId = :userId")
    Optional<ChatSession> findOwnedForUpdate(@org.springframework.data.repository.query.Param("id") Long id,
            @org.springframework.data.repository.query.Param("userId") Long userId);
}
