package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.DocumentConversation;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface DocumentConversationRepository extends JpaRepository<DocumentConversation, Long> {
    Optional<DocumentConversation> findByIdAndOwnerId(Long id, Long ownerId);
    long countByOwnerId(Long ownerId);
    long countByOwnerIdAndActiveSinceAfter(Long ownerId, java.time.LocalDateTime since);
    Page<DocumentConversation> findByOwnerId(Long ownerId, Pageable pageable);
    Page<DocumentConversation> findByOwnerIdAndTitleContainingIgnoreCase(Long ownerId, String title, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from DocumentConversation c where c.id = :id and c.ownerId = :owner")
    Optional<DocumentConversation> lockOwned(@Param("id") Long id, @Param("owner") Long owner);

    @Query("select c from DocumentConversation c where c.ownerId = :owner and :scanId member of c.scanIds order by c.id")
    List<DocumentConversation> findByOwnerAndDocument(@Param("owner") Long owner, @Param("scanId") Long scanId);
}
