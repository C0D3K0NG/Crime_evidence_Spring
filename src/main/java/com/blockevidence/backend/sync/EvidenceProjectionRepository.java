package com.blockevidence.backend.sync;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EvidenceProjectionRepository extends JpaRepository<EvidenceProjection, String>,
        JpaSpecificationExecutor<EvidenceProjection> {

    /**
     * G3 (design section 5 step 3b): one atomic upsert-with-compare-and-set. {@code WHERE
     * evidence_projection.version <= EXCLUDED.version} means a stale/out-of-order write can never regress the
     * projection - defensive only, since single-consumer checkpoint-sequential processing should never produce one.
     */
    @Modifying
    @Query(value = """
            INSERT INTO evidence_projection
                (evidence_id, case_id, evidence_type, status, version, current_custodian, created_by, created_at,
                 updated_at, last_action, last_reason)
            VALUES
                (:evidenceId, :caseId, :evidenceType, :status, :version, :currentCustodian, :createdBy, :createdAt,
                 :updatedAt, :lastAction, :lastReason)
            ON CONFLICT (evidence_id) DO UPDATE SET
                case_id = EXCLUDED.case_id, evidence_type = EXCLUDED.evidence_type, status = EXCLUDED.status,
                version = EXCLUDED.version, current_custodian = EXCLUDED.current_custodian,
                updated_at = EXCLUDED.updated_at, last_action = EXCLUDED.last_action, last_reason = EXCLUDED.last_reason
            WHERE evidence_projection.version <= EXCLUDED.version
            """, nativeQuery = true)
    void upsert(@Param("evidenceId") String evidenceId, @Param("caseId") String caseId,
            @Param("evidenceType") String evidenceType, @Param("status") String status, @Param("version") int version,
            @Param("currentCustodian") String currentCustodian, @Param("createdBy") String createdBy,
            @Param("createdAt") Instant createdAt, @Param("updatedAt") Instant updatedAt,
            @Param("lastAction") String lastAction, @Param("lastReason") String lastReason);

    /**
     * C5: the integrity sweep's repair. Same columns as {@link #upsert} but WITHOUT its version guard: the sweep has just
     * read the ledger, which is the source of truth, so a projection row AHEAD of the ledger (impossible through G3,
     * possible only if the table was edited) is put back too. Event sync stays safe afterwards: its upsert only ever
     * moves a row forward, and its activity insert is keyed by txId.
     */
    @Modifying
    @Query(value = """
            INSERT INTO evidence_projection
                (evidence_id, case_id, evidence_type, status, version, current_custodian, created_by, created_at,
                 updated_at, last_action, last_reason)
            VALUES
                (:evidenceId, :caseId, :evidenceType, :status, :version, :currentCustodian, :createdBy, :createdAt,
                 :updatedAt, :lastAction, :lastReason)
            ON CONFLICT (evidence_id) DO UPDATE SET
                case_id = EXCLUDED.case_id, evidence_type = EXCLUDED.evidence_type, status = EXCLUDED.status,
                version = EXCLUDED.version, current_custodian = EXCLUDED.current_custodian,
                created_by = EXCLUDED.created_by, created_at = EXCLUDED.created_at,
                updated_at = EXCLUDED.updated_at, last_action = EXCLUDED.last_action, last_reason = EXCLUDED.last_reason
            """, nativeQuery = true)
    void forceResync(@Param("evidenceId") String evidenceId, @Param("caseId") String caseId,
            @Param("evidenceType") String evidenceType, @Param("status") String status, @Param("version") int version,
            @Param("currentCustodian") String currentCustodian, @Param("createdBy") String createdBy,
            @Param("createdAt") Instant createdAt, @Param("updatedAt") Instant updatedAt,
            @Param("lastAction") String lastAction, @Param("lastReason") String lastReason);

    List<EvidenceProjection> findByCaseId(String caseId);

    // H2: aggregate counts for the dashboard. Native so Postgres does the grouping, not the JVM.
    @Query(value = "select status, count(*) from evidence_projection group by status", nativeQuery = true)
    List<Object[]> countByStatus();

    @Query(value = "select evidence_type, count(*) from evidence_projection group by evidence_type", nativeQuery = true)
    List<Object[]> countByType();

    @Query(value = "select case_id, count(*) from evidence_projection where case_id is not null group by case_id "
            + "order by count(*) desc limit 20", nativeQuery = true)
    List<Object[]> countByCaseTop20();

    // A5 (D-111): the same three aggregates, limited to the ids a scoped user may see. Callers never pass an empty
    // collection (an empty IN list is invalid SQL): EvidenceAccessService.ReadScope.isEmpty() short-circuits first.
    @Query(value = "select status, count(*) from evidence_projection where evidence_id in (:ids) group by status",
            nativeQuery = true)
    List<Object[]> countByStatusIn(@Param("ids") Collection<String> ids);

    @Query(value = "select evidence_type, count(*) from evidence_projection where evidence_id in (:ids) "
            + "group by evidence_type", nativeQuery = true)
    List<Object[]> countByTypeIn(@Param("ids") Collection<String> ids);

    @Query(value = "select case_id, count(*) from evidence_projection where case_id is not null and evidence_id in (:ids) "
            + "group by case_id order by count(*) desc limit 20", nativeQuery = true)
    List<Object[]> countByCaseTop20In(@Param("ids") Collection<String> ids);

    /**
     * A5 (D-111): every evidence id a COLLECTOR / FORENSIC_ANALYST / PROSECUTOR may see, except pending-transfer
     * receipts (those come from the ledger, EvidenceAccessService.scopeFor). Must stay in step with
     * EvidenceAccessService.canRead: case membership (case_evidence + case_members), registrant and custodian (this
     * projection, ids stored as text), and wrapped content keys.
     */
    @Query(value = """
            select ce.evidence_id from case_evidence ce join case_members cm on cm.case_id = ce.case_id
             where cm.user_id = :userId
            union
            select p.evidence_id from evidence_projection p
             where lower(p.created_by) = lower(:userIdText) or lower(p.current_custodian) = lower(:userIdText)
            union
            select k.evidence_id from evidence_content_keys k where k.user_id = :userId
            """, nativeQuery = true)
    List<String> findReadableEvidenceIds(@Param("userId") UUID userId, @Param("userIdText") String userIdText);
}
