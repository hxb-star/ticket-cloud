package com.ticketcloud.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.user.dto.AdminRoleView;
import com.ticketcloud.user.dto.AdminUserResponse;
import com.ticketcloud.user.entity.Role;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.entity.UserRole;
import com.ticketcloud.user.mapper.RoleMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.mapper.UserRoleMapper;
import com.ticketcloud.user.security.RolePermissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class RbacService {

    private static final Logger log = LoggerFactory.getLogger(RbacService.class);

    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final UserRoleMapper userRoleMapper;

    public RbacService(UserMapper userMapper,
                       RoleMapper roleMapper,
                       UserRoleMapper userRoleMapper) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
    }

    public List<String> roleCodesOf(Long userId) {
        List<UserRole> links = userRoleMapper.selectList(
                Wrappers.<UserRole>lambdaQuery().eq(UserRole::getUserId, userId));
        if (links.isEmpty()) {
            return List.of();
        }
        List<Long> roleIds = links.stream().map(UserRole::getRoleId).distinct().toList();
        return roleMapper.selectBatchIds(roleIds).stream()
                .map(Role::getCode)
                .toList();
    }

    public List<String> permsOf(Long userId) {
        return new ArrayList<>(RolePermissions.permissionsOf(roleCodesOf(userId)));
    }

    @Transactional
    public void assignRoles(Long userId, List<String> roleCodes) {
        if (userMapper.selectById(userId) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }

        List<String> codes = roleCodes == null ? List.of() : roleCodes.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        List<Role> roles = codes.isEmpty()
                ? List.of()
                : roleMapper.selectList(Wrappers.<Role>lambdaQuery().in(Role::getCode, codes));
        if (roles.size() != codes.size()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "包含不存在的角色");
        }

        List<String> current = roleCodesOf(userId);
        boolean removingLastSuperAdmin = current.contains(RolePermissions.SUPER_ADMIN)
                && !codes.contains(RolePermissions.SUPER_ADMIN)
                && countSuperAdmins() <= 1;
        if (removingLastSuperAdmin) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "系统至少需要保留一个超级管理员");
        }

        userRoleMapper.delete(Wrappers.<UserRole>lambdaQuery().eq(UserRole::getUserId, userId));
        for (Role role : roles) {
            UserRole link = new UserRole();
            link.setUserId(userId);
            link.setRoleId(role.getId());
            userRoleMapper.insert(link);
        }
    }

    @Transactional
    public void assignDefaultRole(Long userId) {
        try {
            Role userRole = roleMapper.selectOne(
                    Wrappers.<Role>lambdaQuery().eq(Role::getCode, RolePermissions.USER));
            if (userRole == null) {
                log.warn("role 表还没有 USER 角色，跳过用户 {} 的默认角色分配；请执行 09-rbac.sql", userId);
                return;
            }
            UserRole link = new UserRole();
            link.setUserId(userId);
            link.setRoleId(userRole.getId());
            userRoleMapper.insert(link);
        } catch (DataAccessException e) {
            // 旧库还没执行 09-rbac.sql 时 role 表可能不存在。
            // 默认角色分配失败不能阻塞注册，管理员补跑迁移脚本即可。
            log.warn("默认角色分配失败，跳过用户 {}；请确认已执行 09-rbac.sql", userId, e);
        }
    }

    public List<AdminRoleView> listRoles() {
        return roleMapper.selectList(Wrappers.<Role>lambdaQuery().orderByAsc(Role::getId))
                .stream()
                .map(this::toRoleView)
                .toList();
    }

    public List<AdminUserResponse> listUsers(String keyword) {
        LambdaQueryWrapper<User> query = Wrappers.<User>lambdaQuery().orderByAsc(User::getId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> w.like(User::getUsername, kw).or().like(User::getNickname, kw));
        }
        List<User> users = userMapper.selectList(query);
        if (users.isEmpty()) {
            return List.of();
        }

        Map<Long, List<Role>> rolesByUser = loadRolesByUser(users);

        return users.stream()
                .map(u -> new AdminUserResponse(
                        u.getId(),
                        u.getUsername(),
                        u.getNickname(),
                        u.getPhone(),
                        u.getStatus(),
                        rolesByUser.getOrDefault(u.getId(), List.of()).stream()
                                .map(this::toRoleView)
                                .toList()))
                .toList();
    }

    private Map<Long, List<Role>> loadRolesByUser(List<User> users) {
        List<Long> userIds = users.stream().map(User::getId).toList();
        List<UserRole> links = userRoleMapper.selectList(
                Wrappers.<UserRole>lambdaQuery().in(UserRole::getUserId, userIds));
        if (links.isEmpty()) {
            return Map.of();
        }

        Map<Long, Role> roles = roleMapper.selectBatchIds(
                        links.stream().map(UserRole::getRoleId).distinct().toList())
                .stream()
                .collect(Collectors.toMap(Role::getId, r -> r));

        Map<Long, List<Role>> result = new HashMap<>();
        for (UserRole link : links) {
            Role role = roles.get(link.getRoleId());
            if (role != null) {
                result.computeIfAbsent(link.getUserId(), k -> new ArrayList<>()).add(role);
            }
        }
        return result;
    }

    private AdminRoleView toRoleView(Role role) {
        return new AdminRoleView(
                role.getCode(),
                role.getName(),
                role.getDescription(),
                new ArrayList<>(RolePermissions.permissionsOf(role.getCode())));
    }

    private long countSuperAdmins() {
        Role superRole = roleMapper.selectOne(
                Wrappers.<Role>lambdaQuery().eq(Role::getCode, RolePermissions.SUPER_ADMIN));
        if (superRole == null) {
            return 0;
        }
        Long count = userRoleMapper.selectCount(
                Wrappers.<UserRole>lambdaQuery().eq(UserRole::getRoleId, superRole.getId()));
        return count == null ? 0 : count;
    }
}
