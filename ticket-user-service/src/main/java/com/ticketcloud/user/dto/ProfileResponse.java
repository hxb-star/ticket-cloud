package com.ticketcloud.user.dto;

public class ProfileResponse {

    private Long userId;
    private String username;
    private String nickname;
    private String phone;

    public ProfileResponse() {}

    public ProfileResponse(Long userId, String username, String nickname, String phone) {
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
        this.phone = phone;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
}
