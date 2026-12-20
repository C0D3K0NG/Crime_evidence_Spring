package com.blockevidence.backend.notification;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    Page<Notification> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    // A5 (D-111): a scoped user's notifications, without those about items they can no longer see (e.g. after being
    // removed from the case). Notifications not about one item (evidence_id null) always stay.
    @Query("select n from Notification n where n.userId = :userId and (n.evidenceId is null or n.evidenceId in :ids) "
            + "order by n.createdAt desc")
    Page<Notification> findForUserWithin(@Param("userId") UUID userId, @Param("ids") Collection<String> ids,
            Pageable pageable);

    @Query("select n from Notification n where n.userId = :userId and n.evidenceId is null order by n.createdAt desc")
    Page<Notification> findForUserWithoutEvidence(@Param("userId") UUID userId, Pageable pageable);

    long countByUserIdAndReadAtIsNull(UUID userId);

    Optional<Notification> findByIdAndUserId(UUID id, UUID userId);
}
