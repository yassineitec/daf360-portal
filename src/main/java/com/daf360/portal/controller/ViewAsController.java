package com.daf360.portal.controller;

import com.daf360.portal.entity.Role;
import com.daf360.portal.entity.User;
import com.daf360.portal.repository.UserRepository;
import com.daf360.portal.service.ViewAsService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * « Voir en tant que » (V143) — the shell's user menu entry, its role picker and the
 * « Revenir à mon rôle » banner. See {@link ViewAsService} for the rules.
 *
 * <p>Every check runs on the account's REAL role ({@link ViewAsService#isAllowed}), never on
 * the borrowed one — so a borrowed role without the permission can still be left.
 * After a POST or DELETE the caller reloads: /api/me is evicted and returns the new token.
 */
@RestController
@RequestMapping("/api/view-as")
@RequiredArgsConstructor
public class ViewAsController {

    private final ViewAsService viewAsService;
    private final UserRepository userRepository;

    public record RoleOption(Long id, String name) {}

    public record ViewAsState(
            boolean allowed,
            Long activeRoleId,
            String activeRoleName,
            Instant expiresAt,
            String realRoleName,
            List<RoleOption> roles) {}

    public record StartRequest(Long roleId) {}

    /** State for the shell: may the button show, is a role borrowed, which roles to offer. */
    @GetMapping
    public ResponseEntity<ViewAsState> state(Authentication auth) {
        User user = currentUser(auth);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(stateOf(user));
    }

    @PostMapping
    public ResponseEntity<?> start(@RequestBody StartRequest body, Authentication auth,
                                   HttpServletRequest request) {
        User user = currentUser(auth);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!viewAsService.isAllowed(user)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Réservé aux comptes techniques autorisés"));
        }
        if (body == null || body.roleId() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "roleId requis"));
        }
        try {
            viewAsService.start(user, body.roleId(), clientIp(request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        return ResponseEntity.ok(stateOf(user));
    }

    /** « Revenir à mon rôle ». Always allowed for the caller's own account. */
    @DeleteMapping
    public ResponseEntity<ViewAsState> stop(Authentication auth, HttpServletRequest request) {
        User user = currentUser(auth);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        viewAsService.stop(user.getId(), clientIp(request));
        return ResponseEntity.ok(stateOf(user));
    }

    private ViewAsState stateOf(User user) {
        boolean allowed = viewAsService.isAllowed(user);
        var active = viewAsService.active(user).orElse(null);
        Role real = user.getRole();
        List<RoleOption> roles = allowed
                ? viewAsService.selectableRoles().stream()
                        .map(r -> new RoleOption(r.getId(), r.getFrenchName()))
                        .toList()
                : List.of();
        return new ViewAsState(
                allowed,
                active != null ? active.role().getId() : null,
                active != null ? active.role().getFrenchName() : null,
                active != null ? active.expiresAt() : null,
                real != null ? real.getFrenchName() : null,
                roles);
    }

    /** Principal is the user id (JWT subject), as in MeController. */
    private User currentUser(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof String s)) return null;
        try {
            return userRepository.findById(Long.valueOf(s)).orElse(null);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) return forwarded.split(",")[0].trim();
        return request.getRemoteAddr();
    }
}
