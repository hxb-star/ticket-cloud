package com.ticketcloud.user.dto;

import java.util.List;

public class AdminRoleView {

    private String code;
    private String name;
    private String description;
    private List<String> permissions;

    public AdminRoleView() {
    }

    public AdminRoleView(String code, String name, String description, List<String> permissions) {
        this.code = code;
        this.name = name;
        this.description = description;
        this.permissions = permissions;
    }

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public List<String> getPermissions() { return permissions; }
    public void setPermissions(List<String> permissions) { this.permissions = permissions; }
}
