package com.ticketcloud.user.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

public class AssignRolesRequest {

    @NotNull(message = "roleCodes 不能为空")
    private List<String> roleCodes = List.of();

    public List<String> getRoleCodes() { return roleCodes; }
    public void setRoleCodes(List<String> roleCodes) { this.roleCodes = roleCodes; }
}
