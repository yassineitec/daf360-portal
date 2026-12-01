package com.daf360.portal.service;

import com.daf360.portal.entity.Role;
import com.daf360.portal.entity.User;
import com.daf360.portal.repository.RoleRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * « Voir en tant que » — a TECHNICAL account borrows another role's permissions and
 * country scope, to see the platform exactly as that role does (V143).
 *
 * <p>Allowed only when BOTH hold, always checked on the account's REAL role:
 * <ul>
 *   <li>the account is technical: {@code Users.is_employee = 0} (V96 — test / machine accounts);</li>
 *   <li>its real role grants {@link #PERMISSION}.</li>
 * </ul>
 * Checking the real role is what keeps « Revenir à mon rôle » available while a role
 * without the permission is borrowed.
 *
 * <p>The identity never changes (same user id): only roleId, permissions and pays scope in
 * the token do. Every backend reads those from the portal token, so nothing else changes.
 * Ends at logout and after {@link #MAX_DURATION}.
 *
 * <p>Plain JDBC on the primary datasource rather than a JPA entity: the portal runs with
 * {@code ddl-auto: validate}, and a table it merely reads must not be able to stop it booting.
 */
@Slf4j
@Service
public class ViewAsService {

    public static final String PERMISSION = "ADMIN_VIEW_AS_ROLE";
    public static final Duration MAX_DURATION = Duration.ofHours(8);

    private final JdbcTemplate jdbc;
    private final RoleRepository roleRepository;
    private final UserSyncService userSyncService;
    private final CacheManager cacheManager;
    private final AuditLogService auditLogService;

    public ViewAsService(DataSource dataSource, RoleRepository roleRepository,
                         @Lazy UserSyncService userSyncService, CacheManager cacheManager,
                         AuditLogService auditLogService) {
        this.jdbc = new JdbcTemplate(dataSource); // @Primary = DAF360_HR, where Users/Roles live
        this.roleRepository = roleRepository;
        this.userSyncService = userSyncService;
        this.cacheManager = cacheManager;
        this.auditLogService = auditLogService;
    }

    /** One active « voir en tant que »: the borrowed role and when it ends. */
    public record Active(Role role, Instant expiresAt) {}

    /** Technical account whose REAL role grants the permission. */
    public boolean isAllowed(User user) {
        if (user == null || !Boolean.FALSE.equals(user.getIsEmployee())) return false;
        return userSyncService.extractPermissions(user.getRole()).contains(PERMISSION);
    }

    /**
     * The borrowed role, if one is active AND still allowed. A row that no longer qualifies
     * (expired, role deleted, account back to a person, permission withdrawn) is ignored —
     * the user simply gets their real role — and removed.
     */
    public Optional<Active> active(User user) {
        if (user == null) return Optional.empty();
        List<Object[]> rows;
        try {
            rows = jdbc.query(
                    "SELECT role_id, expires_at FROM dbo.user_view_as WHERE user_id = ?",
                    (rs, i) -> new Object[]{ rs.getLong(1), rs.getTimestamp(2) },
                    user.getId());
        } catch (Exception e) {
            // Table not there yet (V143 not applied): the feature is simply off.
            log.debug("user_view_as unreadable: {}", e.getMessage());
            return Optional.empty();
        }
        if (rows.isEmpty()) return Optional.empty();

        Long roleId = (Long) rows.get(0)[0];
        Instant expiresAt = ((Timestamp) rows.get(0)[1]).toInstant();
        Optional<Role> role = roleRepository.findById(roleId)
                .filter(r -> !Boolean.TRUE.equals(r.getDeleted()));

        if (expiresAt.isBefore(Instant.now()) || role.isEmpty() || !isAllowed(user)) {
            delete(user.getId());
            return Optional.empty();
        }
        return Optional.of(new Active(role.get(), expiresAt));
    }

    /** Roles that can be borrowed: every role not soft-deleted, by name. */
    public List<Role> selectableRoles() {
        return roleRepository.findAll().stream()
                .filter(r -> !Boolean.TRUE.equals(r.getDeleted()))
                .sorted(Comparator.comparing(r -> r.getFrenchName() == null ? "" : r.getFrenchName(),
                        String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /** Starts (or replaces) the borrowed role. Caller has checked {@link #isAllowed}. */
    public Active start(User user, Long roleId, String ip) {
        Role role = roleRepository.findById(roleId)
                .filter(r -> !Boolean.TRUE.equals(r.getDeleted()))
                .orElseThrow(() -> new IllegalArgumentException("Rôle introuvable : " + roleId));
        Instant now = Instant.now();
        Instant expiresAt = now.plus(MAX_DURATION);

        delete(user.getId());
        jdbc.update("INSERT INTO dbo.user_view_as (user_id, role_id, started_at, expires_at) VALUES (?, ?, ?, ?)",
                user.getId(), role.getId(), Timestamp.from(now), Timestamp.from(expiresAt));
        evict(user.getId());

        auditLogService.log("VIEW_AS_START", "AUTH", String.valueOf(user.getId()), ip,
                "role " + role.getId() + " " + role.getFrenchName());
        log.info("View-as started: user {} as role {} ({}) until {}",
                user.getId(), role.getId(), role.getFrenchName(), expiresAt);
        return new Active(role, expiresAt);
    }

    /** Back to the real role. Safe to call when nothing is active (logout does). */
    public void stop(Long userId, String ip) {
        if (userId == null) return;
        int removed = delete(userId);
        evict(userId);
        if (removed > 0) {
            auditLogService.log("VIEW_AS_STOP", "AUTH", String.valueOf(userId), ip, null);
            log.info("View-as stopped: user {}", userId);
        }
    }

    private int delete(Long userId) {
        try {
            return jdbc.update("DELETE FROM dbo.user_view_as WHERE user_id = ?", userId);
        } catch (Exception e) {
            log.debug("user_view_as delete skipped: {}", e.getMessage());
            return 0;
        }
    }

    /** /api/me is cached per user: drop it so the new permissions apply immediately. */
    private void evict(Long userId) {
        Cache cache = cacheManager.getCache("userInfo");
        if (cache != null) cache.evict(userId);
    }
}
