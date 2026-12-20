package com.blockevidence.backend.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.blockevidence.backend.model.CaseFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CaseFileRepository extends JpaRepository<CaseFile, UUID> {

    // Case-insensitive to match the unique index on lower(case_number) in V2.
    boolean existsByCaseNumberIgnoreCase(String caseNumber);

    // Same case-insensitive match, used by E3 to resolve the caseId a client sends on evidence registration.
    Optional<CaseFile> findByCaseNumberIgnoreCase(String caseNumber);

    List<CaseFile> findAllByOrderByCreatedAtDesc();

    /**
     * Retest follow-up 2 (A5 for cases, D-116): the cases a scoped role may see - those it leads, created, or is on the
     * team of. One query, newest first like the unscoped list. Used by CaseService.list for every role outside
     * CaseService.SEES_ALL_CASES.
     */
    @Query("""
            select c from CaseFile c
            where c.leadOfficerId = :userId or c.createdBy = :userId
               or exists (select 1 from CaseMember m where m.caseId = c.id and m.userId = :userId)
            order by c.createdAt desc""")
    List<CaseFile> findVisibleTo(@Param("userId") UUID userId);
}
