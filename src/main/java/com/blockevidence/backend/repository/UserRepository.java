package com.blockevidence.backend.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.blockevidence.backend.model.User;
import com.blockevidence.backend.security.Role;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {

    // Case-insensitive to match the unique index on lower(email) in V1.
    Optional<User> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    /** Live audit item 4b: every enabled JUDGE, to wrap a disposal request's content key for them
     *  (EvidenceService.requestDisposal). */
    List<User> findByRoleAndEnabledTrue(Role role);

    /** Live audit item 5d: GET /api/users, the recipient/member pickers. Enabled accounts only, by name. */
    List<User> findByEnabledTrueOrderByFullNameAsc();
}
