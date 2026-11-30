package com.ticketcloud.gateway.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AdminPermissionRulesTest {

    @Test
    void read_routes_require_read_permissions() {
        assertEquals("movie:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/movie/list"));
        assertEquals("movie:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/cinema/list"));
        assertEquals("schedule:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/schedule/list"));
        assertEquals("rbac:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/user/list"));
    }

    @Test
    void write_routes_require_write_permissions() {
        assertEquals("movie:write",
                AdminPermissionRules.requiredPermission("POST", "/api/admin/movie"));
        assertEquals("movie:write",
                AdminPermissionRules.requiredPermission("PATCH", "/api/admin/movie/1/status"));
        assertEquals("schedule:write",
                AdminPermissionRules.requiredPermission("POST", "/api/admin/schedule"));
        assertEquals("rbac:write",
                AdminPermissionRules.requiredPermission("PUT", "/api/admin/user/1/roles"));
    }

    @Test
    void unknown_admin_route_is_denied() {
        assertNull(AdminPermissionRules.requiredPermission("DELETE", "/api/admin/user/1/roles"));
        assertNull(AdminPermissionRules.requiredPermission("GET", "/api/admin/unknown"));
    }
}
