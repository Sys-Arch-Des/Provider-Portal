package com.roomscanner.pp.room.branch;

import com.roomscanner.pp.room.web.ProviderHeader;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/branches")
class BranchController {

    private final BranchService service;

    BranchController(BranchService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    BranchView create(@RequestHeader(ProviderHeader.NAME) UUID providerId, @Valid @RequestBody BranchRequest body) {
        return service.create(providerId, body);
    }

    @GetMapping
    List<BranchView> list(@RequestHeader(ProviderHeader.NAME) UUID providerId) {
        return service.list(providerId);
    }

    @GetMapping("/{branchId}")
    BranchView get(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID branchId) {
        return service.get(providerId, branchId);
    }
}
