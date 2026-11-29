package com.familyfund.identity.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.identity.internal.service.PasswordRecoveryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/password-recovery")
@RequiredArgsConstructor
public class PasswordRecoveryController {
    private final PasswordRecoveryService service;

    public record IssueRequest(@NotBlank @Size(max = 100) String identifier) {}
    public record ResetRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String code,
            @NotBlank @Size(min = 8, max = 72) String password
    ) {
        @Override public String toString() { return "ResetRequest[redacted]"; }
    }

    @PostMapping("/issue")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<PasswordRecoveryService.IssuedCode>> issue(@Valid @RequestBody IssueRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.issue(request.identifier())));
    }

    @PostMapping("/reset")
    public ResponseEntity<ApiResponse<Void>> reset(@Valid @RequestBody ResetRequest request) {
        service.reset(request.code(), request.password());
        return ResponseEntity.ok(ApiResponse.success(null, "Đã đặt lại mật khẩu"));
    }
}
