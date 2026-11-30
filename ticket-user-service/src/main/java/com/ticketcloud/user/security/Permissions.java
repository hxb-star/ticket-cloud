package com.ticketcloud.user.security;

public final class Permissions {

    private Permissions() {
    }

    public static final String MOVIE_READ = "movie:read";
    public static final String MOVIE_WRITE = "movie:write";
    public static final String SCHEDULE_READ = "schedule:read";
    public static final String SCHEDULE_WRITE = "schedule:write";
    public static final String RBAC_READ = "rbac:read";
    public static final String RBAC_WRITE = "rbac:write";
}
