package com.blockevidence.backend.dto;

import java.util.UUID;

import com.blockevidence.backend.security.Role;

/**
 * Live audit item 5d: one entry of GET /api/users, for the transfer-recipient and add-member pickers. Deliberately
 * three fields and nothing else. Email, department, created date and enabled flag are left out because any
 * authenticated role can call this, and a picker needs only "who" and "what role" (F4: least personal data on any
 * surface that does not need it).
 */
public record UserSummaryResponse(UUID id, String name, Role role) {
}
