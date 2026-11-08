package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** user 是 MySQL 保留字，@TableName 必须带反引号，否则 SQL 语法错误。 */
@TableName("`user`")
public class User {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 登录用户名，全局唯一 */
    private String username;
    /** 密码哈希（BCrypt），不存明文 */
    private String password;
    /** 用户昵称 */
    private String nickname;
    /** 手机号 */
    private String phone;
    /** 账号状态：1 正常，0 禁用 */
    private Integer status;
    /** 注册时间 */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
