package com.daf360.portal.service;

import com.daf360.portal.dto.MeResponse;
import com.daf360.portal.dto.PaysScope;
import com.daf360.portal.entity.Pays;
import com.daf360.portal.entity.Role;
import com.daf360.portal.entity.User;
import com.daf360.portal.config.AppProperties;
import com.daf360.portal.repository.EmployeeProfileRepository;
import com.daf360.portal.repository.PaysRepository;
import com.daf360.portal.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock UserRepository             userRepository;
    @Mock PaysRepository             paysRepository;
    @Mock EmployeeProfileRepository  employeeProfileRepository;
    @Mock UserSyncService            userSyncService;
    @Mock AppProperties              appProperties;
    // Mockito answers Optional.empty() for active(): no « voir en tant que » in these tests.
    @Mock ViewAsService              viewAsService;

    private UserService userService;

    @BeforeEach
    void setUp() {
        // Stub the jwt sub-object so buildRhToken() doesn't NPE
        AppProperties.Jwt jwt = new AppProperties.Jwt();
        when(appProperties.getJwt()).thenReturn(jwt);
        when(appProperties.getJwtSecret()).thenReturn("daf360-change-me-in-production-32chars");

        userService = new UserService(userRepository, paysRepository,
                employeeProfileRepository, userSyncService, appProperties, viewAsService);
    }

    private User buildUser(Long id, Role role) {
        User u = new User();
        u.setId(id);
        u.setFullName("Alice Martin");
        u.setEmail("alice@corp.com");
        u.setAzureUpn("alice@corp.onmicrosoft.com");
        u.setAzureOid("oid-secret");
        u.setPassword("hashed-secret");
        u.setRefreshToken("refresh-uuid-secret");
        u.setMs365AccessToken("ms-access-secret");
        u.setMs365RefreshToken("ms-refresh-secret");
        u.setEmployeeId("EMP001");
        u.setPaysId(1L);
        u.setRole(role);
        return u;
    }

    @Test
    void getUserInfo_returnsCorrectPublicFields() {
        Role role = new Role();
        role.setId(2L);
        role.setFrenchName("RH Manager");
        role.setPermissions(List.of("RH_READ", "GET_USERS"));

        Pays pays = new Pays();
        pays.setId(1L);
        pays.setIsoCode("TN");

        when(userRepository.findById(7L)).thenReturn(Optional.of(buildUser(7L, role)));
        when(paysRepository.findById(1L)).thenReturn(Optional.of(pays));
        when(employeeProfileRepository.findByUserId(7L)).thenReturn(Optional.empty());
        when(userSyncService.extractPaysScope(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(PaysScope.of(List.of(179L, 53L, 185L)));

        MeResponse response = userService.getUserInfo(7L);

        assertThat(response.getUserId()).isEqualTo(7L);
        assertThat(response.getFullName()).isEqualTo("Alice Martin");
        assertThat(response.getEmail()).isEqualTo("alice@corp.com");
        assertThat(response.getAzureUpn()).isEqualTo("alice@corp.onmicrosoft.com");
        assertThat(response.getRoleId()).isEqualTo(2L);
        assertThat(response.getRoleName()).isEqualTo("RH Manager");
        assertThat(response.getPermissions()).containsExactlyInAnyOrder("RH_READ", "GET_USERS");
        assertThat(response.getPaysId()).isEqualTo(1L);
        assertThat(response.getIsoCode()).isEqualTo("TN");
        assertThat(response.getEmployeeId()).isEqualTo("EMP001");
        // The role's country scope, not the user's own pays_id (which is 1L here)
        assertThat(response.getPaysScopeAll()).isFalse();
        assertThat(response.getPaysIds()).containsExactlyInAnyOrder(179L, 53L, 185L);
    }

    @Test
    void getUserInfo_showAllRole_reportsUnrestrictedScope() {
        Role role = new Role();
        role.setId(2L);
        role.setFrenchName("Administrateur");
        role.setPermissions(List.of());

        when(userRepository.findById(7L)).thenReturn(Optional.of(buildUser(7L, role)));
        when(paysRepository.findById(1L)).thenReturn(Optional.empty());
        when(employeeProfileRepository.findByUserId(7L)).thenReturn(Optional.empty());
        when(userSyncService.extractPaysScope(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(PaysScope.unrestricted());

        MeResponse response = userService.getUserInfo(7L);

        assertThat(response.getPaysScopeAll()).isTrue();
        assertThat(response.getPaysIds()).isEmpty();
    }

    @Test
    void getUserInfo_nullScope_degradesToOwnCountryNotUnrestricted() {
        Role role = new Role();
        role.setId(2L);
        role.setFrenchName("Collaborateur");
        role.setPermissions(List.of());

        when(userRepository.findById(7L)).thenReturn(Optional.of(buildUser(7L, role)));
        when(paysRepository.findById(1L)).thenReturn(Optional.empty());
        when(employeeProfileRepository.findByUserId(7L)).thenReturn(Optional.empty());
        // extractPaysScope left unstubbed → returns null

        MeResponse response = userService.getUserInfo(7L);

        assertThat(response.getPaysScopeAll()).isFalse();
        assertThat(response.getPaysIds()).containsExactly(1L); // the user's own pays_id
    }

    @Test
    void getUserInfo_neverExposesSensitiveFields() throws Exception {
        Role role = new Role();
        role.setId(1L);
        role.setFrenchName("Collaborateur");
        role.setPermissions(List.of());

        when(userRepository.findById(1L)).thenReturn(Optional.of(buildUser(1L, role)));
        when(paysRepository.findById(1L)).thenReturn(Optional.empty());
        when(employeeProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());

        MeResponse response = userService.getUserInfo(1L);

        ObjectMapper mapper = new ObjectMapper();
        String json = mapper.writeValueAsString(response);

        assertThat(json).doesNotContain("hashed-secret");
        assertThat(json).doesNotContain("refresh-uuid-secret");
        assertThat(json).doesNotContain("ms-access-secret");
        assertThat(json).doesNotContain("ms-refresh-secret");
        assertThat(json).doesNotContain("oid-secret");
    }

    @Test
    void getUserInfo_userNotFound_throwsEntityNotFoundException() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.getUserInfo(99L))
            .isInstanceOf(EntityNotFoundException.class)
            .hasMessageContaining("99");
    }

    @Test
    void getUserInfo_noRole_returnsNullRoleFieldsAndEmptyPermissions() {
        User user = buildUser(3L, null);
        user.setRole(null);

        when(userRepository.findById(3L)).thenReturn(Optional.of(user));
        when(paysRepository.findById(1L)).thenReturn(Optional.empty());
        when(employeeProfileRepository.findByUserId(3L)).thenReturn(Optional.empty());

        MeResponse response = userService.getUserInfo(3L);

        assertThat(response.getRoleId()).isNull();
        assertThat(response.getRoleName()).isNull();
        assertThat(response.getPermissions()).isEmpty();
        assertThat(response.getIsoCode()).isNull();
    }
}
