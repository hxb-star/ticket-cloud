package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.entity.Role;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.entity.UserRole;
import com.ticketcloud.user.mapper.RoleMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.mapper.UserRoleMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketcloud.user.security.Permissions;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RbacServiceTest {

    private UserMapper userMapper;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private RbacService rbacService;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, User.class);
        TableInfoHelper.initTableInfo(assistant, Role.class);
        TableInfoHelper.initTableInfo(assistant, UserRole.class);
    }

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        roleMapper = mock(RoleMapper.class);
        userRoleMapper = mock(UserRoleMapper.class);
        rbacService = new RbacService(userMapper, roleMapper, userRoleMapper);
    }

    private Role role(Long id, String code) {
        Role r = new Role();
        r.setId(id);
        r.setCode(code);
        r.setName(code);
        return r;
    }

    private UserRole link(Long userId, Long roleId) {
        UserRole ur = new UserRole();
        ur.setUserId(userId);
        ur.setRoleId(roleId);
        return ur;
    }

    @Test
    void perms_of_merges_all_roles() {
        when(userRoleMapper.selectList(any())).thenReturn(List.of(link(1L, 10L), link(1L, 20L)));
        when(roleMapper.selectBatchIds(any())).thenReturn(List.of(
                role(10L, "MOVIE_ADMIN"), role(20L, "SCHEDULE_ADMIN")));

        List<String> perms = rbacService.permsOf(1L);

        assertEquals(List.of(
                Permissions.MOVIE_READ,
                Permissions.MOVIE_WRITE,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE), perms);
    }

    @Test
    void assign_roles_rejects_unknown_role_code() {
        User user = new User();
        user.setId(1L);
        when(userMapper.selectById(1L)).thenReturn(user);
        when(roleMapper.selectList(any())).thenReturn(List.of(role(10L, "MOVIE_ADMIN")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> rbacService.assignRoles(1L, List.of("MOVIE_ADMIN", "NOT_EXISTS")));

        assertTrue(e.getMessage().contains("不存在的角色"));
        verify(userRoleMapper, never()).delete(any());
    }

    @Test
    void assign_roles_rejects_removing_last_super_admin() {
        User user = new User();
        user.setId(1L);
        when(userMapper.selectById(1L)).thenReturn(user);

        when(userRoleMapper.selectList(any())).thenReturn(List.of(link(1L, 1L)));
        when(roleMapper.selectBatchIds(any())).thenReturn(List.of(role(1L, "SUPER_ADMIN")));
        when(roleMapper.selectOne(any())).thenReturn(role(1L, "SUPER_ADMIN"));
        when(userRoleMapper.selectCount(any())).thenReturn(1L);
        when(roleMapper.selectList(any())).thenReturn(List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> rbacService.assignRoles(1L, List.of()));

        assertTrue(e.getMessage().contains("至少需要保留一个超级管理员"));
        verify(userRoleMapper, never()).delete(any());
    }

    @Test
    void assign_roles_replaces_links_in_order() {
        User user = new User();
        user.setId(1L);
        when(userMapper.selectById(1L)).thenReturn(user);
        when(roleMapper.selectList(any())).thenReturn(List.of(role(10L, "MOVIE_ADMIN")));
        when(userRoleMapper.selectList(any())).thenReturn(List.of());

        rbacService.assignRoles(1L, List.of("MOVIE_ADMIN"));

        verify(userRoleMapper).delete(any());
        verify(userRoleMapper).insert(argThat((UserRole link) -> link.getUserId().equals(1L)
                && link.getRoleId().equals(10L)));
    }

    @Test
    void default_role_is_skipped_when_role_table_is_not_initialized() {
        when(roleMapper.selectOne(any())).thenReturn(null);

        assertDoesNotThrow(() -> rbacService.assignDefaultRole(1L));
        verify(userRoleMapper, never()).insert(any(UserRole.class));
    }
}
