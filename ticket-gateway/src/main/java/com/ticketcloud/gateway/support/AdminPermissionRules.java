package com.ticketcloud.gateway.support;

import org.springframework.util.AntPathMatcher;

import java.util.List;

/**
 * /api/admin/** 的权限映射。规则必须「具体到宽泛」，否则会被宽泛规则提前匹配。
 */
public final class AdminPermissionRules {

    private AdminPermissionRules() {
    }

    private record Rule(String method, String pattern, String permission) {
    }

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private static final List<Rule> RULES = List.of(
            new Rule("PUT", "/api/admin/user/*/roles", AdminPermissions.RBAC_WRITE),

            new Rule("GET", "/api/admin/movie/**", AdminPermissions.MOVIE_READ),
            new Rule("GET", "/api/admin/cinema/**", AdminPermissions.MOVIE_READ),
            new Rule("POST", "/api/admin/movie", AdminPermissions.MOVIE_WRITE),
            new Rule("POST", "/api/admin/movie/**", AdminPermissions.MOVIE_WRITE),
            new Rule("PUT", "/api/admin/movie/**", AdminPermissions.MOVIE_WRITE),
            new Rule("PATCH", "/api/admin/movie/**", AdminPermissions.MOVIE_WRITE),
            new Rule("DELETE", "/api/admin/movie/**", AdminPermissions.MOVIE_WRITE),

            new Rule("GET", "/api/admin/schedule/**", AdminPermissions.SCHEDULE_READ),
            new Rule("POST", "/api/admin/schedule", AdminPermissions.SCHEDULE_WRITE),
            new Rule("POST", "/api/admin/schedule/**", AdminPermissions.SCHEDULE_WRITE),
            new Rule("PUT", "/api/admin/schedule/**", AdminPermissions.SCHEDULE_WRITE),
            new Rule("PATCH", "/api/admin/schedule/**", AdminPermissions.SCHEDULE_WRITE),
            new Rule("DELETE", "/api/admin/schedule/**", AdminPermissions.SCHEDULE_WRITE),

            new Rule("GET", "/api/admin/user/**", AdminPermissions.RBAC_READ),
            new Rule("GET", "/api/admin/role/**", AdminPermissions.RBAC_READ)
    );

    /**
     * @return 所需权限；未登记的 /api/admin/** 路径返回 null，调用方必须拒绝。
     */
    public static String requiredPermission(String method, String path) {
        for (Rule rule : RULES) {
            if (rule.method().equalsIgnoreCase(method) && MATCHER.match(rule.pattern(), path)) {
                return rule.permission();
            }
        }
        return null;
    }
}
