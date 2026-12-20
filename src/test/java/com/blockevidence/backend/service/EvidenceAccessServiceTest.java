package com.blockevidence.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.crypto.EvidenceContentKeyRepository;
import com.blockevidence.backend.domain.EvidenceStatus;
import com.blockevidence.backend.domain.EvidenceType;
import com.blockevidence.backend.exception.ApiException;
import com.blockevidence.backend.ledger.LedgerAction;
import com.blockevidence.backend.ledger.LedgerEvidenceRecord;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.model.CaseEvidenceLink;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.CaseMemberRepository;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.sync.EvidenceProjectionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;

/**
 * A5 (D-111): the rule itself, one source of access at a time, for every role. The endpoint-by-endpoint matrix against
 * real Postgres is {@code integration.CaseScopedReadIntegrationTest}.
 */
class EvidenceAccessServiceTest {

    static final String EV = "EV-11111111-1111-1111-1111-111111111111";

    final LedgerService ledger = mock(LedgerService.class);
    final CaseEvidenceLinkRepository links = mock(CaseEvidenceLinkRepository.class);
    final CaseMemberRepository members = mock(CaseMemberRepository.class);
    final EvidenceContentKeyRepository keys = mock(EvidenceContentKeyRepository.class);
    final EvidenceProjectionRepository projections = mock(EvidenceProjectionRepository.class);
    final AuditService audit = mock(AuditService.class);
    final EvidenceAccessService access = new EvidenceAccessService(ledger, links, members, keys, projections, audit);

    final UUID caseId = UUID.randomUUID();
    final String registrant = UUID.randomUUID().toString();
    final String custodian = UUID.randomUUID().toString();

    static AuthenticatedUser user(Role role) {
        return new AuthenticatedUser(UUID.randomUUID(), role.name().toLowerCase() + "@example.org", role);
    }

    LedgerEvidenceRecord record(String createdBy, String currentCustodian, LedgerEvidenceRecord.Transfer transfer) {
        Instant t = Instant.parse("2026-12-20T10:00:00Z");
        return new LedgerEvidenceRecord(EV, "CASE-1", EvidenceType.PHYSICAL, EvidenceStatus.COLLECTED, 2, null, null, null,
                null, null, createdBy, "COLLECTOR", t, createdBy, "COLLECTOR", t, LedgerAction.CREATED, null, currentCustodian,
                LedgerEvidenceRecord.Disposal.none(), transfer);
    }

    LedgerEvidenceRecord plain() {
        return record(registrant, custodian, LedgerEvidenceRecord.Transfer.none());
    }

    LedgerEvidenceRecord.Transfer transfer(LedgerEvidenceRecord.TransferState state, String to) {
        return new LedgerEvidenceRecord.Transfer(state, custodian, to, Role.FORENSIC_ANALYST, "r", null,
                Instant.parse("2026-12-20T10:00:00Z"), null, null);
    }

    void linkedToCaseWithMember(UUID member) {
        when(links.findByEvidenceId(EV)).thenReturn(Optional.of(new CaseEvidenceLink(caseId, EV, UUID.randomUUID(),
                Instant.parse("2026-12-20T10:00:00Z"))));
        lenient().when(members.existsByCaseIdAndUserId(caseId, member)).thenReturn(true);
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "AUDITOR", "JUDGE", "ADMIN" })
    void oversightRolesSeeEveryItemWithoutAnyQuery(Role role) {
        assertThat(access.canRead(user(role), plain())).isTrue();
        assertThat(access.scopeFor(user(role)).everything()).isTrue();
        verify(links, never()).findByEvidenceId(anyString());
        verify(projections, never()).findReadableEvidenceIds(any(), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void aScopedRoleWithNoConnectionSeesNothing(Role role) {
        when(links.findByEvidenceId(EV)).thenReturn(Optional.empty());
        assertThat(access.canRead(user(role), plain())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void aCaseMemberSees(Role role) {
        AuthenticatedUser u = user(role);
        linkedToCaseWithMember(u.userId());
        assertThat(access.canRead(u, plain())).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void aMemberOfAnotherCaseDoesNot(Role role) {
        AuthenticatedUser u = user(role);
        linkedToCaseWithMember(UUID.randomUUID()); // somebody else is the member
        assertThat(access.canRead(u, plain())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void theRegistrantSees(Role role) {
        AuthenticatedUser u = user(role);
        assertThat(access.canRead(u, record(u.userId().toString(), custodian, LedgerEvidenceRecord.Transfer.none()))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void theCurrentCustodianSees(Role role) {
        AuthenticatedUser u = user(role);
        assertThat(access.canRead(u, record(registrant, u.userId().toString(), LedgerEvidenceRecord.Transfer.none()))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void thePendingReceiverSeesButNotOnceTheTransferIsResolved(Role role) {
        AuthenticatedUser u = user(role);
        String me = u.userId().toString();
        assertThat(access.canRead(u, record(registrant, custodian,
                transfer(LedgerEvidenceRecord.TransferState.PENDING, me)))).isTrue();
        when(links.findByEvidenceId(EV)).thenReturn(Optional.empty());
        assertThat(access.canRead(u, record(registrant, custodian,
                transfer(LedgerEvidenceRecord.TransferState.REJECTED, me)))).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = { "COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR" })
    void aWrappedKeyHolderSees(Role role) {
        AuthenticatedUser u = user(role);
        when(links.findByEvidenceId(EV)).thenReturn(Optional.empty());
        when(keys.existsByEvidenceIdAndUserId(EV, u.userId())).thenReturn(true);
        assertThat(access.canRead(u, plain())).isTrue();
    }

    @Test
    void noUserSeesNothing() {
        assertThat(access.canRead(null, plain())).isFalse();
    }

    @Test
    void aRefusalIsTheSameNotFoundAsAMissingItemAndIsAudited() {
        AuthenticatedUser outsider = user(Role.FORENSIC_ANALYST);
        when(links.findByEvidenceId(EV)).thenReturn(Optional.empty());
        when(ledger.getEvidence(EV)).thenReturn(Optional.of(plain()));

        assertThatThrownBy(() -> access.requireReadable(outsider, EV)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e.getCode()).isEqualTo("NOT_FOUND");
            assertThat(e.getMessage()).isEqualTo("Evidence " + EV + " does not exist");
        });
        verify(audit).recordDenied(eq(AuditAction.ACCESS_DENIED), eq(EV), anyString());

        String missing = "EV-22222222-2222-2222-2222-222222222222";
        when(ledger.getEvidence(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> access.requireReadable(outsider, missing)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getCode()).isEqualTo("NOT_FOUND");
            assertThat(e.getMessage()).isEqualTo("Evidence " + missing + " does not exist");
        });
    }

    @Test
    void anAuditFailureDoesNotChangeTheRefusal() {
        AuthenticatedUser outsider = user(Role.COLLECTOR);
        when(links.findByEvidenceId(EV)).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new IllegalStateException("audit table down")).when(audit)
                .recordDenied(any(), anyString(), anyString());
        assertThatThrownBy(() -> access.requireReadable(outsider, plain()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void theScopeUnionsTheSqlSourcesWithPendingTransfersFromTheLedger() {
        AuthenticatedUser u = user(Role.PROSECUTOR);
        when(projections.findReadableEvidenceIds(u.userId(), u.userId().toString())).thenReturn(List.of("EV-A", "EV-B"));
        when(ledger.findPendingTransferIds(u.userId().toString())).thenReturn(List.of("EV-B", "EV-C"));

        var scope = access.scopeFor(u);

        assertThat(scope.everything()).isFalse();
        assertThat(scope.ids()).containsExactlyInAnyOrder("EV-A", "EV-B", "EV-C");
        assertThat(scope.permits("EV-C")).isTrue();
        assertThat(scope.permits("EV-Z")).isFalse();
    }

    @Test
    void aLedgerOutageKeepsTheSqlPartOfTheScope() {
        AuthenticatedUser u = user(Role.COLLECTOR);
        when(projections.findReadableEvidenceIds(u.userId(), u.userId().toString())).thenReturn(List.of("EV-A"));
        when(ledger.findPendingTransferIds(anyString())).thenThrow(new IllegalStateException("peer down"));

        assertThat(access.scopeFor(u).ids()).containsExactly("EV-A");
    }

    @Test
    void anEmptyScopeSaysSoSoCallersSkipTheirInQuery() {
        AuthenticatedUser u = user(Role.FORENSIC_ANALYST);
        when(projections.findReadableEvidenceIds(any(), anyString())).thenReturn(List.of());
        when(ledger.findPendingTransferIds(anyString())).thenReturn(List.of());

        var scope = access.scopeFor(u);
        assertThat(scope.isEmpty()).isTrue();
        assertThat(EvidenceAccessService.ReadScope.EVERYTHING.isEmpty()).isFalse();
    }
}
