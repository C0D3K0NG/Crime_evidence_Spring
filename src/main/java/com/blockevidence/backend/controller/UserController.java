package com.blockevidence.backend.controller;

import java.util.List;

import com.blockevidence.backend.dto.UserSummaryResponse;
import com.blockevidence.backend.security.Permissions;
import com.blockevidence.backend.service.UserDirectoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Live audit item 5d: feeds the frontend's user pickers so nobody has to paste a raw UUID. Read-only. */
@RestController
@RequestMapping("/api/users")
@Tag(name = "Users", description = "Read-only directory of enabled users: id, name and role only.")
public class UserController {

    private final UserDirectoryService directory;

    public UserController(UserDirectoryService directory) {
        this.directory = directory;
    }

    @GetMapping
    @PreAuthorize(Permissions.LIST_USERS)
    @Operation(summary = "List enabled users", description = "Any authenticated role. Returns only id, name and role of "
            + "enabled accounts, sorted by name; never email, department or any other account field.")
    public List<UserSummaryResponse> list() {
        return directory.listEnabled();
    }
}
