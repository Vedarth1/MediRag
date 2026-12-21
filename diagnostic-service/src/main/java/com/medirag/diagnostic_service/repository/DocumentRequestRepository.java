package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.DocumentRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface DocumentRequestRepository extends JpaRepository<DocumentRequest,Long> {
    Optional<DocumentRequest> findByConversationIdAndRequestKey(Long conversationId,String requestKey);
    long countByConversationId(Long conversationId);
}
