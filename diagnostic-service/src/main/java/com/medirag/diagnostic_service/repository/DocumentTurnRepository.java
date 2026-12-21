package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.DocumentTurn;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface DocumentTurnRepository extends JpaRepository<DocumentTurn, Long> {
    long countByConversationId(Long conversationId);
    java.util.Optional<DocumentTurn> findByIdAndConversationId(Long id, Long conversationId);
    List<DocumentTurn> findTop5ByConversationIdOrderByIdDesc(Long conversationId);
    Page<DocumentTurn> findByConversationId(Long conversationId, Pageable pageable);
}
