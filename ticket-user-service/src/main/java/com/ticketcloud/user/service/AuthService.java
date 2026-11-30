package com.ticketcloud.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.user.dto.LoginResponse;
import com.ticketcloud.user.dto.ProfileResponse;
import com.ticketcloud.user.dto.RegisterRequest;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.security.JwtUtil;
import com.ticketcloud.user.security.RolePermissions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class AuthService {

    /** 用户名不存在与密码错误共用同一句提示，避免用户名枚举 */
    private static final String BAD_CREDENTIALS = "用户名或密码错误";

    private final UserMapper userMapper;
    private final AccountMapper accountMapper;
    private final JwtUtil jwtUtil;
    private final PasswordEncoder passwordEncoder;
    private final RbacService rbacService;
    private final BigDecimal initialBalance;

    public AuthService(UserMapper userMapper,
                       AccountMapper accountMapper,
                       JwtUtil jwtUtil,
                       PasswordEncoder passwordEncoder,
                       RbacService rbacService,
                       @Value("${ticket.account.initial-balance:0}") BigDecimal initialBalance) {
        this.userMapper = userMapper;
        this.accountMapper = accountMapper;
        this.jwtUtil = jwtUtil;
        this.passwordEncoder = passwordEncoder;
        this.rbacService = rbacService;
        this.initialBalance = initialBalance;
    }

    /**
     * 注册。用户与账户必须在同一个本地事务里 —— 只建了用户没建账户，
     * 该用户之后所有涉及余额的操作都会拿不到账户。
     */
    @Transactional
    public Long register(RegisterRequest req) {
        Long exists = userMapper.selectCount(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, req.getUsername()));
        if (exists != null && exists > 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户名已被占用");
        }

        User user = new User();
        user.setUsername(req.getUsername());
        user.setPassword(passwordEncoder.encode(req.getPassword()));
        user.setNickname(req.getNickname() == null || req.getNickname().isBlank()
                ? req.getUsername() : req.getNickname());
        user.setPhone(req.getPhone());
        user.setStatus(1);
        userMapper.insert(user);

        Account account = new Account();
        account.setUserId(user.getId());
        account.setBalance(initialBalance);
        account.setFrozenBalance(BigDecimal.ZERO);
        account.setVersion(0);
        accountMapper.insert(account);

        // 默认角色分配失败不能阻塞注册：旧库未执行 09-rbac.sql 时直接跳过。
        rbacService.assignDefaultRole(user.getId());

        return user.getId();
    }

    public LoginResponse login(String username, String password) {
        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));

        // 用户名不存在与密码错误返回完全相同的提示 —— 否则等于给攻击者做了用户名枚举
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BusinessException(ResultCode.FORBIDDEN, "账号已被禁用，请联系管理员");
        }

        List<String> roles = rbacService.roleCodesOf(user.getId());
        List<String> permissions = new ArrayList<>(RolePermissions.permissionsOf(roles));
        String token = jwtUtil.generate(user.getId(), user.getUsername(), permissions);
        return new LoginResponse(token, user.getId(), user.getUsername(),
                user.getNickname(), roles, permissions);
    }

    public ProfileResponse getProfile(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }
        return new ProfileResponse(user.getId(), user.getUsername(), user.getNickname(), user.getPhone());
    }
}
