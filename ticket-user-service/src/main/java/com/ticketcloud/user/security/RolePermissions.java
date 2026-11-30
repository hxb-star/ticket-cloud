package com.ticketcloud.user.security;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public final class RolePermissions {

    private RolePermissions() {
    }

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String MOVIE_ADMIN = "MOVIE_ADMIN";
    public static final String SCHEDULE_ADMIN = "SCHEDULE_ADMIN";
    public static final String USER = "USER";

    private static final Map<String, Set<String>> ROLE_PERMISSIONS = Map.of(
            SUPER_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.MOVIE_WRITE,
                    Permissions.SCHEDULE_READ,
                    Permissions.SCHEDULE_WRITE,
                    Permissions.RBAC_READ,
                    Permissions.RBAC_WRITE),
            MOVIE_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.MOVIE_WRITE),
            SCHEDULE_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.SCHEDULE_READ,
                    Permissions.SCHEDULE_WRITE),
            USER, Set.of()
    );

    public static Set<String> permissionsOf(String roleCode) {
        return ROLE_PERMISSIONS.getOrDefault(roleCode, Set.of());
    }

    public static Set<String> permissionsOf(Collection<String> roleCodes) {
        Set<String> merged = new TreeSet<>();
        for (String code : roleCodes) {
            merged.addAll(permissionsOf(code));
        }
        return merged;
    }
}
