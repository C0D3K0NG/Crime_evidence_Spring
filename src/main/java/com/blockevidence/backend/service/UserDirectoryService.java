package com.blockevidence.backend.service;

import java.util.List;

import com.blockevidence.backend.dto.UserSummaryResponse;
import com.blockevidence.backend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Live audit item 5d (DECISIONS D-110): the read-only user directory behind GET /api/users. Not A4 (admin user
 * management, still unbuilt): nothing here creates, edits or disables an account. Disabled accounts are left out,
 * because the backend would refuse them as a transfer receiver or case member anyway (CustodyService, CaseService).
 */
@Service
public class UserDirectoryService {

    private final UserRepository users;

    public UserDirectoryService(UserRepository users) {
        this.users = users;
    }

    @Transactional(readOnly = true)
    public List<UserSummaryResponse> listEnabled() {
        return users.findByEnabledTrueOrderByFullNameAsc().stream()
                .map(u -> new UserSummaryResponse(u.getId(), u.getFullName(), u.getRole())).toList();
    }
}
