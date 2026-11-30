package com.ticketcloud.user.dto;

import java.util.List;

public class AdminUserResponse {

    private Long userId;
    private String username;
    private String nickname;
    private String phone;
    private Integer status;
    private List<AdminRoleView> roles;

    public AdminUserResponse() {
    }

    public AdminUserResponse(Long userId, String username, String nickname, String phone,
                             Integer status, List<AdminRoleView> roles) {
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
        this.phone = phone;
        this.status = status;
        this.roles = roles;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
    public List<AdminRoleView> getRoles() { return roles; }
    public void setRoles(List<AdminRoleView> roles) { this.roles = roles; }
}
