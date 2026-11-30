package com.ticketcloud.user.security;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RolePermissionsTest {

    @Test
    void super_admin_has_all_permissions() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.MOVIE_WRITE,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE,
                Permissions.RBAC_READ,
                Permissions.RBAC_WRITE
        ), RolePermissions.permissionsOf("SUPER_ADMIN"));
    }

    @Test
    void movie_admin_only_has_movie_permissions() {
        assertEquals(Set.of(Permissions.MOVIE_READ, Permissions.MOVIE_WRITE),
                RolePermissions.permissionsOf("MOVIE_ADMIN"));
    }

    @Test
    void schedule_admin_can_read_movies_but_not_write_them() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE
        ), RolePermissions.permissionsOf("SCHEDULE_ADMIN"));
    }

    @Test
    void plain_user_has_no_admin_permissions() {
        assertTrue(RolePermissions.permissionsOf("USER").isEmpty());
        assertTrue(RolePermissions.permissionsOf("UNKNOWN").isEmpty());
    }

    @Test
    void multiple_roles_are_merged_into_a_sorted_set() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.MOVIE_WRITE,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE
        ), RolePermissions.permissionsOf(List.of("MOVIE_ADMIN", "SCHEDULE_ADMIN")));
    }
}
