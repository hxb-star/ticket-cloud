# 后台管理 + 多角色 RBAC + 前端 TS→JS 迁移 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法跟踪进度。
>
> **本计划不包含 git commit 步骤。** 用户全局规则要求不自动提交、不自动 push。每个任务以验证命令结束；需要提交时由用户明确要求后再执行。

**目标：** 新增影片管理、排片管理、用户角色分配三个后台页面，实现用户-角色多对多 RBAC，并把前端从 TypeScript 全量迁移到 JavaScript。

**架构：** 网关统一校验 JWT 中的 `perms`，按「方法 + 路径」映射到权限点；user-service 管理角色与用户角色，movie-service 管理影片/影院/场次并通过 Feign 调 seat-service 生成座位；前端使用 Pinia 保存角色与权限，路由守卫和菜单按权限过滤。

**技术栈：** Spring Cloud Gateway、Spring Boot 3、MyBatis-Plus、OpenFeign、Vue 3、Pinia、Vue Router、Element Plus、Vite。

**规格来源：** `docs/superpowers/specs/2026-11-30-admin-rbac-js-migration-design.md`

---

## 阶段一：RBAC 数据与 user-service

### 任务 1：role / user_role 表与种子数据

**文件：**
- 修改：`docker/init-sql/02-ticket-user.sql`
- 修改：`docker/init-sql/07-seed-data.sql`
- 创建：`docker/init-sql/09-rbac.sql`

- [ ] **步骤 1：在 02-ticket-user.sql 的 account 表之后加入两张表**

```sql
CREATE TABLE IF NOT EXISTS role (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  code        VARCHAR(32) NOT NULL,
  name        VARCHAR(64) NOT NULL,
  description VARCHAR(255),
  created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_role_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE IF NOT EXISTS user_role (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  UNIQUE KEY uk_user_role (user_id, role_id),
  KEY idx_role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-角色关联';
```

- [ ] **步骤 2：在 07-seed-data.sql 的用户与账户段落之后加入角色种子**

```sql
-- ==================== 角色与用户角色 ====================
USE ticket_user;

INSERT INTO role (code, name, description) VALUES
('SUPER_ADMIN',    '超级管理员', '拥有全部后台权限'),
('MOVIE_ADMIN',    '影片管理员', '影片查询、新增、编辑、上下架'),
('SCHEDULE_ADMIN', '排片管理员', '场次查询、新增、编辑、停售'),
('USER',           '普通用户',   '无后台权限');

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'SUPER_ADMIN'
WHERE u.username = 'alice';

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'USER'
WHERE u.username = 'bob';
```

- [ ] **步骤 3：创建 09-rbac.sql，供已有数据卷手工执行**

```sql
SET NAMES utf8mb4;
USE ticket_user;

CREATE TABLE IF NOT EXISTS role (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  code        VARCHAR(32) NOT NULL,
  name        VARCHAR(64) NOT NULL,
  description VARCHAR(255),
  created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_role_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE IF NOT EXISTS user_role (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  UNIQUE KEY uk_user_role (user_id, role_id),
  KEY idx_role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-角色关联';

INSERT IGNORE INTO role (code, name, description) VALUES
('SUPER_ADMIN',    '超级管理员', '拥有全部后台权限'),
('MOVIE_ADMIN',    '影片管理员', '影片查询、新增、编辑、上下架'),
('SCHEDULE_ADMIN', '排片管理员', '场次查询、新增、编辑、停售'),
('USER',           '普通用户',   '无后台权限');

INSERT IGNORE INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'SUPER_ADMIN'
WHERE u.username = 'alice';

INSERT IGNORE INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'USER'
WHERE u.username = 'bob';
```

- [ ] **步骤 4：验证 SQL**

若本地 MySQL 容器在运行：

```bash
docker exec tc-mysql mysql -uroot -p"$(grep '^MYSQL_ROOT_PASSWORD=' docker/.env | cut -d= -f2)" \
  < docker/init-sql/09-rbac.sql
docker exec tc-mysql mysql -uroot -p"$(grep '^MYSQL_ROOT_PASSWORD=' docker/.env | cut -d= -f2)" \
  -e "USE ticket_user; SELECT code FROM role ORDER BY id; SELECT u.username, r.code FROM user_role ur JOIN \`user\` u ON u.id=ur.user_id JOIN role r ON r.id=ur.role_id ORDER BY u.username;"
```

预期：4 个角色；alice → SUPER_ADMIN，bob → USER。
容器未运行则记录「待集成验证」，继续下一任务。

---

### 任务 2：权限常量与角色映射（TDD）

**文件：**
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/security/Permissions.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/security/RolePermissions.java`
- 创建：`ticket-user-service/src/test/java/com/ticketcloud/user/security/RolePermissionsTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.user.security;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RolePermissionsTest {

    @Test
    void super_admin_has_all_permissions() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.MOVIE_WRITE,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE,
                Permissions.RBAC_READ,
                Permissions.RBAC_WRITE
        ), RolePermissions.permissionsOf("SUPER_ADMIN"));
    }

    @Test
    void movie_admin_only_has_movie_permissions() {
        assertEquals(Set.of(Permissions.MOVIE_READ, Permissions.MOVIE_WRITE),
                RolePermissions.permissionsOf("MOVIE_ADMIN"));
    }

    @Test
    void schedule_admin_can_read_movies_but_not_write_them() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE
        ), RolePermissions.permissionsOf("SCHEDULE_ADMIN"));
    }

    @Test
    void plain_user_has_no_admin_permissions() {
        assertTrue(RolePermissions.permissionsOf("USER").isEmpty());
        assertTrue(RolePermissions.permissionsOf("UNKNOWN").isEmpty());
    }

    @Test
    void multiple_roles_are_merged_into_a_sorted_set() {
        assertEquals(Set.of(
                Permissions.MOVIE_READ,
                Permissions.MOVIE_WRITE,
                Permissions.SCHEDULE_READ,
                Permissions.SCHEDULE_WRITE
        ), RolePermissions.permissionsOf(List.of("MOVIE_ADMIN", "SCHEDULE_ADMIN")));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

```bash
mvn -q -pl ticket-user-service -am -Dtest=RolePermissionsTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：编译失败，`Permissions` / `RolePermissions` 不存在。

- [ ] **步骤 3：实现 Permissions.java**

```java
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
```

- [ ] **步骤 4：实现 RolePermissions.java**

```java
package com.ticketcloud.user.security;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public final class RolePermissions {

    private RolePermissions() {
    }

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String MOVIE_ADMIN = "MOVIE_ADMIN";
    public static final String SCHEDULE_ADMIN = "SCHEDULE_ADMIN";
    public static final String USER = "USER";

    private static final Map<String, Set<String>> ROLE_PERMISSIONS = Map.of(
            SUPER_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.MOVIE_WRITE,
                    Permissions.SCHEDULE_READ,
                    Permissions.SCHEDULE_WRITE,
                    Permissions.RBAC_READ,
                    Permissions.RBAC_WRITE),
            MOVIE_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.MOVIE_WRITE),
            SCHEDULE_ADMIN, Set.of(
                    Permissions.MOVIE_READ,
                    Permissions.SCHEDULE_READ,
                    Permissions.SCHEDULE_WRITE),
            USER, Set.of()
    );

    public static Set<String> permissionsOf(String roleCode) {
        return ROLE_PERMISSIONS.getOrDefault(roleCode, Set.of());
    }

    public static Set<String> permissionsOf(Collection<String> roleCodes) {
        Set<String> merged = new TreeSet<>();
        for (String code : roleCodes) {
            merged.addAll(permissionsOf(code));
        }
        return merged;
    }
}
```

- [ ] **步骤 5：运行测试确认通过**

```bash
mvn -q -pl ticket-user-service -am -Dtest=RolePermissionsTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：5 个测试全部 PASS。

---

### 任务 3：Role / UserRole 实体与 Mapper

**文件：**
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/entity/Role.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/entity/UserRole.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/mapper/RoleMapper.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/mapper/UserRoleMapper.java`

- [ ] **步骤 1：创建 Role.java**

```java
package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("role")
public class Role {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String description;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
```

- [ ] **步骤 2：创建 UserRole.java**

```java
package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("user_role")
public class UserRole {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long roleId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getRoleId() { return roleId; }
    public void setRoleId(Long roleId) { this.roleId = roleId; }
}
```

- [ ] **步骤 3：创建两个 Mapper**

```java
package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.Role;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RoleMapper extends BaseMapper<Role> {
}
```

```java
package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.UserRole;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserRoleMapper extends BaseMapper<UserRole> {
}
```

- [ ] **步骤 4：编译验证**

```bash
mvn -q -pl ticket-user-service -am -DskipTests compile
```

预期：BUILD SUCCESS。

---

### 任务 4：RbacService（TDD）

**文件：**
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/service/RbacService.java`
- 创建：`ticket-user-service/src/test/java/com/ticketcloud/user/service/RbacServiceTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.entity.Role;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.entity.UserRole;
import com.ticketcloud.user.mapper.RoleMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.mapper.UserRoleMapper;
import com.ticketcloud.user.security.Permissions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class RbacServiceTest {

    private UserMapper userMapper;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private RbacService rbacService;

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

        // 当前用户只有 SUPER_ADMIN
        when(userRoleMapper.selectList(any())).thenReturn(List.of(link(1L, 1L)));
        when(roleMapper.selectBatchIds(any())).thenReturn(List.of(role(1L, "SUPER_ADMIN")));
        // countSuperAdmins 会先按 code 查 SUPER_ADMIN 角色
        when(roleMapper.selectOne(any())).thenReturn(role(1L, "SUPER_ADMIN"));
        // 系统中只有 1 个 SUPER_ADMIN
        when(userRoleMapper.selectCount(any())).thenReturn(1L);
        // 新角色为空，不触发 selectList 的角色校验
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
        verify(userRoleMapper).insert(argThat(link -> link.getUserId().equals(1L)
                && link.getRoleId().equals(10L)));
    }

    @Test
    void default_role_is_skipped_when_role_table_is_not_initialized() {
        when(roleMapper.selectOne(any())).thenReturn(null);

        assertDoesNotThrow(() -> rbacService.assignDefaultRole(1L));
        verify(userRoleMapper, never()).insert(any());
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

```bash
mvn -q -pl ticket-user-service -am -Dtest=RbacServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：编译失败，`RbacService` 不存在。

- [ ] **步骤 3：实现 RbacService.java**

```java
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
```

- [ ] **步骤 4：先创建任务 6 的三个 DTO，再运行测试**

RbacService 依赖 `AdminRoleView`、`AdminUserResponse`。先按任务 6 的代码创建它们，再运行：

```bash
mvn -q -pl ticket-user-service -am -Dtest=RbacServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：5 个测试全部 PASS。

---

### 任务 5：登录与注册接入 RBAC

**文件：**
- 修改：`ticket-user-service/src/main/java/com/ticketcloud/user/dto/LoginResponse.java`
- 修改：`ticket-user-service/src/main/java/com/ticketcloud/user/service/AuthService.java`
- 修改：`ticket-user-service/src/test/java/com/ticketcloud/user/service/AuthServiceTest.java`

- [ ] **步骤 1：LoginResponse 增加 roles / permissions**

```java
package com.ticketcloud.user.dto;

import java.util.List;

public class LoginResponse {

    private String token;
    private Long userId;
    private String username;
    private String nickname;
    private List<String> roles;
    private List<String> permissions;

    public LoginResponse() {
    }

    public LoginResponse(String token, Long userId, String username, String nickname,
                         List<String> roles, List<String> permissions) {
        this.token = token;
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
        this.roles = roles;
        this.permissions = permissions;
    }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public List<String> getRoles() { return roles; }
    public void setRoles(List<String> roles) { this.roles = roles; }
    public List<String> getPermissions() { return permissions; }
    public void setPermissions(List<String> permissions) { this.permissions = permissions; }
}
```

- [ ] **步骤 2：AuthService 构造器注入 RbacService**

在字段区加入：

```java
    private final RbacService rbacService;
```

构造器签名改为：

```java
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
```

`register` 方法在 `accountMapper.insert(account);` 之后加入：

```java
        // 默认角色分配失败不能阻塞注册：旧库未执行 09-rbac.sql 时直接跳过。
        rbacService.assignDefaultRole(user.getId());
```

`login` 方法把签发 token 的两行替换为：

```java
        List<String> roles = rbacService.roleCodesOf(user.getId());
        List<String> permissions = new ArrayList<>(RolePermissions.permissionsOf(roles));
        String token = jwtUtil.generate(user.getId(), user.getUsername(), permissions);
        return new LoginResponse(token, user.getId(), user.getUsername(),
                user.getNickname(), roles, permissions);
```

同时在 import 区加入：

```java
import com.ticketcloud.user.security.RolePermissions;

import java.util.ArrayList;
```

- [ ] **步骤 3：更新 AuthServiceTest 的构造器**

在字段区加入 `private RbacService rbacService;`，`setUp` 改为：

```java
    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        accountMapper = mock(AccountMapper.class);
        rbacService = mock(RbacService.class);
        authService = new AuthService(
                userMapper,
                accountMapper,
                new JwtUtil(SECRET, 120),
                new BCryptPasswordEncoder(),
                rbacService,
                new BigDecimal("1000.00"));
    }
```

在 `login_issues_token_carrying_user_id` 中，stub 角色并断言权限：

```java
        when(rbacService.roleCodesOf(7L)).thenReturn(List.of("SUPER_ADMIN"));

        LoginResponse resp = authService.login("alice", "123456");

        assertEquals(List.of("SUPER_ADMIN"), resp.getRoles());
        assertTrue(resp.getPermissions().contains("movie:read"));
```

并在 import 区加入：

```java
import java.util.List;
```

- [ ] **步骤 4：运行 user-service 全部测试**

```bash
mvn -q -pl ticket-user-service -am test
```

预期：BUILD SUCCESS，原有测试与新增测试全部通过。

---

### 任务 6：RBAC 管理接口与 DTO

**文件：**
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/dto/AdminRoleView.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/dto/AdminUserResponse.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/dto/AssignRolesRequest.java`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/controller/AdminRbacController.java`

- [ ] **步骤 1：创建 AdminRoleView.java**

```java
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
```

- [ ] **步骤 2：创建 AdminUserResponse.java**

```java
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
```

- [ ] **步骤 3：创建 AssignRolesRequest.java**

```java
package com.ticketcloud.user.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

public class AssignRolesRequest {

    @NotNull(message = "roleCodes 不能为空")
    private List<String> roleCodes = List.of();

    public List<String> getRoleCodes() { return roleCodes; }
    public void setRoleCodes(List<String> roleCodes) { this.roleCodes = roleCodes; }
}
```

- [ ] **步骤 4：创建 AdminRbacController.java**

```java
package com.ticketcloud.user.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.AdminRoleView;
import com.ticketcloud.user.dto.AdminUserResponse;
import com.ticketcloud.user.dto.AssignRolesRequest;
import com.ticketcloud.user.service.RbacService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台 RBAC 接口。权限校验在网关完成，这里只信任网关下发的身份。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminRbacController {

    private final RbacService rbacService;

    public AdminRbacController(RbacService rbacService) {
        this.rbacService = rbacService;
    }

    @GetMapping("/role/list")
    public Result<List<AdminRoleView>> roles() {
        return Result.success(rbacService.listRoles());
    }

    @GetMapping("/user/list")
    public Result<List<AdminUserResponse>> users(
            @RequestParam(required = false) String keyword) {
        return Result.success(rbacService.listUsers(keyword));
    }

    @PutMapping("/user/{id}/roles")
    public Result<Void> assignRoles(@PathVariable Long id,
                                    @Valid @RequestBody AssignRolesRequest req) {
        rbacService.assignRoles(id, req.getRoleCodes());
        return Result.success();
    }
}
```

- [ ] **步骤 5：编译并运行测试**

```bash
mvn -q -pl ticket-user-service -am test
```

预期：BUILD SUCCESS。

---

## 阶段二：网关权限校验

### 任务 7：权限规则与 JWT 过滤（TDD）

**文件：**
- 创建：`ticket-gateway/src/main/java/com/ticketcloud/gateway/support/AdminPermissions.java`
- 创建：`ticket-gateway/src/main/java/com/ticketcloud/gateway/support/AdminPermissionRules.java`
- 创建：`ticket-gateway/src/test/java/com/ticketcloud/gateway/support/AdminPermissionRulesTest.java`
- 修改：`ticket-gateway/src/main/java/com/ticketcloud/gateway/support/UnauthorizedWriter.java`
- 修改：`ticket-gateway/src/main/java/com/ticketcloud/gateway/filter/JwtAuthFilter.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.gateway.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdminPermissionRulesTest {

    @Test
    void read_routes_require_read_permissions() {
        assertEquals("movie:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/movie/list"));
        assertEquals("movie:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/cinema/list"));
        assertEquals("schedule:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/schedule/list"));
        assertEquals("rbac:read",
                AdminPermissionRules.requiredPermission("GET", "/api/admin/user/list"));
    }

    @Test
    void write_routes_require_write_permissions() {
        assertEquals("movie:write",
                AdminPermissionRules.requiredPermission("POST", "/api/admin/movie"));
        assertEquals("movie:write",
                AdminPermissionRules.requiredPermission("PATCH", "/api/admin/movie/1/status"));
        assertEquals("schedule:write",
                AdminPermissionRules.requiredPermission("POST", "/api/admin/schedule"));
        assertEquals("rbac:write",
                AdminPermissionRules.requiredPermission("PUT", "/api/admin/user/1/roles"));
    }

    @Test
    void unknown_admin_route_is_denied() {
        assertNull(AdminPermissionRules.requiredPermission("DELETE", "/api/admin/user/1/roles"));
        assertNull(AdminPermissionRules.requiredPermission("GET", "/api/admin/unknown"));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

```bash
mvn -q -pl ticket-gateway -am -Dtest=AdminPermissionRulesTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：编译失败，相关类不存在。

- [ ] **步骤 3：创建 AdminPermissions.java**

```java
package com.ticketcloud.gateway.support;

public final class AdminPermissions {

    private AdminPermissions() {
    }

    public static final String MOVIE_READ = "movie:read";
    public static final String MOVIE_WRITE = "movie:write";
    public static final String SCHEDULE_READ = "schedule:read";
    public static final String SCHEDULE_WRITE = "schedule:write";
    public static final String RBAC_READ = "rbac:read";
    public static final String RBAC_WRITE = "rbac:write";
}
```

- [ ] **步骤 4：创建 AdminPermissionRules.java**

```java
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
```

- [ ] **步骤 5：运行规则测试确认通过**

```bash
mvn -q -pl ticket-gateway -am -Dtest=AdminPermissionRulesTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：3 个测试全部 PASS。

- [ ] **步骤 6：给 UnauthorizedWriter 增加通用写出方法与 403**

把类改为：

```java
package com.ticketcloud.gateway.support;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Component
public class UnauthorizedWriter {

    public Mono<Void> write(ServerHttpResponse response, String message) {
        return write(response, HttpStatus.UNAUTHORIZED, 401, message);
    }

    public Mono<Void> writeForbidden(ServerHttpResponse response, String message) {
        return write(response, HttpStatus.FORBIDDEN, 403, message);
    }

    private Mono<Void> write(ServerHttpResponse response, HttpStatus status,
                             int code, String message) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":" + code + ",\"message\":\"" + message
                + "\",\"data\":null,\"success\":false}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
```

- [ ] **步骤 7：JwtAuthFilter 增加 admin 权限校验**

在解析出 `Claims claims` 之后、构造 `mutated` 之前插入：

```java
        if (path.startsWith("/api/admin/")) {
            String required = AdminPermissionRules.requiredPermission(
                    exchange.getRequest().getMethod().name(), path);
            List<?> perms = claims.get("perms", List.class);
            if (required == null || perms == null || !perms.contains(required)) {
                return unauthorizedWriter.writeForbidden(exchange.getResponse(), "没有权限");
            }
        }
```

import 区加入：

```java
import com.ticketcloud.gateway.support.AdminPermissionRules;
```

- [ ] **步骤 8：补充 JwtAuthFilterTest 用例**

在测试类中加入：

```java
    private String adminToken(long userId, String... perms) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("perms", List.of(perms))
                .issuedAt(new Date(now))
                .expiration(new Date(now + 60_000))
                .signWith(key)
                .compact();
    }

    @Test
    void admin_route_without_permission_returns_403() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/admin/movie/list")
                        .header("Authorization", "Bearer " + adminToken(1L)));

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.FORBIDDEN, exchange.getResponse().getStatusCode());
        verify(chain, never()).filter(any());
    }

    @Test
    void admin_route_with_required_permission_passes() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/admin/movie/list")
                        .header("Authorization", "Bearer " + adminToken(1L, "movie:read")));
        when(chain.filter(any())).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        verify(chain).filter(any());
        assertNull(exchange.getResponse().getStatusCode());
    }
```

import 区加入 `java.util.List`。

- [ ] **步骤 9：运行网关测试**

```bash
mvn -q -pl ticket-gateway -am test
```

预期：BUILD SUCCESS。

---

### 任务 8：网关管理路由

**文件：**
- 修改：`ticket-gateway/src/main/resources/application.yml`

- [ ] **步骤 1：在现有 routes 列表中加入两条**

```yaml
            - id: admin-movie-service
              uri: lb://ticket-movie-service
              predicates:
                - Path=/api/admin/movie/**,/api/admin/schedule/**,/api/admin/cinema/**
            - id: admin-user-service
              uri: lb://ticket-user-service
              predicates:
                - Path=/api/admin/user/**,/api/admin/role/**
```

- [ ] **步骤 2：验证 YAML 可解析**

```bash
mvn -q -pl ticket-gateway -am -DskipTests package
```

预期：BUILD SUCCESS。

---

## 阶段三：movie-service 与 seat-service

### 任务 9：seat-service 座位初始化接口（TDD）

**文件：**
- 创建：`ticket-seat-service/src/main/java/com/ticketcloud/seat/dto/SeatInitRequest.java`
- 创建：`ticket-seat-service/src/main/java/com/ticketcloud/seat/service/SeatInitService.java`
- 创建：`ticket-seat-service/src/main/java/com/ticketcloud/seat/controller/InternalSeatController.java`
- 创建：`ticket-seat-service/src/test/java/com/ticketcloud/seat/service/SeatInitServiceTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.seat.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SeatInitServiceTest {

    private SeatMapper seatMapper;
    private SeatInitService service;

    @BeforeEach
    void setUp() {
        seatMapper = mock(SeatMapper.class);
        service = new SeatInitService(seatMapper);
    }

    private SeatInitRequest request(Long scheduleId, Integer rows, Integer cols) {
        SeatInitRequest req = new SeatInitRequest();
        req.setScheduleId(scheduleId);
        req.setRows(rows);
        req.setCols(cols);
        return req;
    }

    @Test
    void creates_six_by_eight_seats_when_empty() {
        when(seatMapper.selectCount(any())).thenReturn(0L);

        int count = service.init(request(1L, 6, 8));

        assertEquals(48, count);
        verify(seatMapper, times(48)).insert(any(Seat.class));
    }

    @Test
    void is_idempotent_when_seats_exist() {
        when(seatMapper.selectCount(any())).thenReturn(48L);

        int count = service.init(request(1L, 6, 8));

        assertEquals(48, count);
        verify(seatMapper, never()).insert(any(Seat.class));
    }

    @Test
    void rejects_oversized_grid() {
        assertThrows(BusinessException.class, () -> service.init(request(1L, 100, 100)));
        verify(seatMapper, never()).insert(any(Seat.class));
    }

    @Test
    void defaults_to_six_by_eight() {
        when(seatMapper.selectCount(any())).thenReturn(0L);

        assertEquals(48, service.init(request(1L, null, null)));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

```bash
mvn -q -pl ticket-seat-service -am -Dtest=SeatInitServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：编译失败。

- [ ] **步骤 3：创建 SeatInitRequest.java**

```java
package com.ticketcloud.seat.dto;

public class SeatInitRequest {

    private Long scheduleId;
    private Integer rows;
    private Integer cols;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Integer getRows() { return rows; }
    public void setRows(Integer rows) { this.rows = rows; }
    public Integer getCols() { return cols; }
    public void setCols(Integer cols) { this.cols = cols; }
}
```

- [ ] **步骤 4：创建 SeatInitService.java**

```java
package com.ticketcloud.seat.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SeatInitService {

    private static final int DEFAULT_ROWS = 6;
    private static final int DEFAULT_COLS = 8;
    private static final int MAX_SEATS = 1000;

    private final SeatMapper seatMapper;

    public SeatInitService(SeatMapper seatMapper) {
        this.seatMapper = seatMapper;
    }

    @Transactional
    public int init(SeatInitRequest req) {
        if (req == null || req.getScheduleId() == null || req.getScheduleId() <= 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "scheduleId 不合法");
        }

        int rows = req.getRows() == null ? DEFAULT_ROWS : req.getRows();
        int cols = req.getCols() == null ? DEFAULT_COLS : req.getCols();
        if (rows <= 0 || cols <= 0 || (long) rows * cols > MAX_SEATS) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "座位网格不合法，单场最多 " + MAX_SEATS + " 个座位");
        }

        Long existing = seatMapper.selectCount(
                Wrappers.<Seat>lambdaQuery().eq(Seat::getScheduleId, req.getScheduleId()));
        if (existing != null && existing > 0) {
            return existing.intValue();
        }

        int count = 0;
        for (int rowNo = 1; rowNo <= rows; rowNo++) {
            for (int colNo = 1; colNo <= cols; colNo++) {
                Seat seat = new Seat();
                seat.setScheduleId(req.getScheduleId());
                seat.setRowNo(rowNo);
                seat.setColNo(colNo);
                seat.setSeatType(0);
                seat.setStatus(0);
                seat.setVersion(0);
                seatMapper.insert(seat);
                count++;
            }
        }
        return count;
    }
}
```

- [ ] **步骤 5：创建 InternalSeatController.java**

```java
package com.ticketcloud.seat.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.service.SeatInitService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 服务间内部接口。路径不在 /api/** 下，网关不转发，外网不可达。
 */
@RestController
@RequestMapping("/internal/seat")
public class InternalSeatController {

    private final SeatInitService seatInitService;

    public InternalSeatController(SeatInitService seatInitService) {
        this.seatInitService = seatInitService;
    }

    @PostMapping("/init")
    public Result<Integer> init(@RequestBody SeatInitRequest req) {
        return Result.success(seatInitService.init(req));
    }
}
```

- [ ] **步骤 6：运行测试确认通过**

```bash
mvn -q -pl ticket-seat-service -am test
```

预期：BUILD SUCCESS。

---

### 任务 10：movie-service 引入 Feign

**文件：**
- 修改：`ticket-movie-service/pom.xml`
- 修改：`ticket-movie-service/src/main/java/com/ticketcloud/movie/MovieServiceApplication.java`
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/client/SeatInitClient.java`

- [ ] **步骤 1：pom.xml 加入两个依赖**

在 `spring-cloud-starter-alibaba-nacos-discovery` 之后加入：

```xml
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-openfeign</artifactId>
    </dependency>
    <!-- 必须显式声明：openfeign 里的 loadbalancer 是 optional，不传递 -->
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-loadbalancer</artifactId>
    </dependency>
```

- [ ] **步骤 2：启动类开启 Feign**

```java
package com.ticketcloud.movie;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * scanBasePackages 必须比包声明宽一层到 com.ticketcloud ——
 * 否则 ticket-common 里的 GlobalExceptionHandler 不会被扫描到，
 * 业务异常会兜底成 500。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@MapperScan("com.ticketcloud.movie.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.movie.client")
public class MovieServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(MovieServiceApplication.class, args);
    }
}
```

- [ ] **步骤 3：创建 SeatInitClient.java**

```java
package com.ticketcloud.movie.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "ticket-seat-service")
public interface SeatInitClient {

    @PostMapping("/internal/seat/init")
    Result<Integer> init(@RequestBody Map<String, Object> body);
}
```

- [ ] **步骤 4：编译验证**

```bash
mvn -q -pl ticket-movie-service -am -DskipTests compile
```

预期：BUILD SUCCESS。

---

### 任务 11：影片与影院管理接口

**文件：**
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/dto/MovieUpsertRequest.java`
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/controller/admin/AdminMovieController.java`
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/controller/admin/AdminCinemaController.java`
- 修改：`ticket-movie-service/src/main/java/com/ticketcloud/movie/service/MovieService.java`

- [ ] **步骤 1：创建 MovieUpsertRequest.java**

```java
package com.ticketcloud.movie.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public class MovieUpsertRequest {

    @NotBlank(message = "片名不能为空")
    @Size(max = 128, message = "片名最多 128 字")
    private String title;

    @Size(max = 64, message = "导演最多 64 字")
    private String director;

    @Size(max = 255, message = "主演最多 255 字")
    private String actors;

    @NotNull(message = "片长不能为空")
    @Min(value = 1, message = "片长必须大于 0")
    private Integer durationMin;

    @DecimalMin(value = "0.0", message = "评分最低 0.0")
    @DecimalMax(value = "10.0", message = "评分最高 10.0")
    private BigDecimal rating;

    @NotNull(message = "上映日期不能为空")
    private LocalDate releaseDate;

    @NotNull(message = "状态不能为空")
    @Min(value = 0, message = "状态只能是 0 或 1")
    @Max(value = 1, message = "状态只能是 0 或 1")
    private Integer status;

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDirector() { return director; }
    public void setDirector(String director) { this.director = director; }
    public String getActors() { return actors; }
    public void setActors(String actors) { this.actors = actors; }
    public Integer getDurationMin() { return durationMin; }
    public void setDurationMin(Integer durationMin) { this.durationMin = durationMin; }
    public BigDecimal getRating() { return rating; }
    public void setRating(BigDecimal rating) { this.rating = rating; }
    public LocalDate getReleaseDate() { return releaseDate; }
    public void setReleaseDate(LocalDate releaseDate) { this.releaseDate = releaseDate; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
```

- [ ] **步骤 2：MovieService 增加管理方法**

在现有 `getById` 之后加入：

```java
    public List<Movie> listAll() {
        return movieMapper.selectList(
                Wrappers.<Movie>lambdaQuery().orderByAsc(Movie::getId));
    }

    public Movie create(MovieUpsertRequest req) {
        Movie movie = new Movie();
        apply(movie, req);
        movieMapper.insert(movie);
        return movie;
    }

    public Movie update(Long id, MovieUpsertRequest req) {
        Movie movie = getById(id);
        apply(movie, req);
        movieMapper.updateById(movie);
        return movie;
    }

    public void updateStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "状态只能是 0 或 1");
        }
        Movie movie = getById(id);
        movie.setStatus(status);
        movieMapper.updateById(movie);
    }

    private void apply(Movie movie, MovieUpsertRequest req) {
        movie.setTitle(req.getTitle().trim());
        movie.setDirector(req.getDirector());
        movie.setActors(req.getActors());
        movie.setDurationMin(req.getDurationMin());
        movie.setRating(req.getRating());
        movie.setReleaseDate(req.getReleaseDate());
        movie.setStatus(req.getStatus());
    }
```

import 区加入：

```java
import com.ticketcloud.movie.dto.MovieUpsertRequest;
```

- [ ] **步骤 3：创建 AdminMovieController.java**

```java
package com.ticketcloud.movie.controller.admin;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.MovieUpsertRequest;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.service.MovieService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/movie")
public class AdminMovieController {

    private final MovieService movieService;

    public AdminMovieController(MovieService movieService) {
        this.movieService = movieService;
    }

    @GetMapping("/list")
    public Result<List<Movie>> list() {
        return Result.success(movieService.listAll());
    }

    @PostMapping
    public Result<Movie> create(@Valid @RequestBody MovieUpsertRequest req) {
        return Result.success(movieService.create(req));
    }

    @PutMapping("/{id}")
    public Result<Movie> update(@PathVariable Long id,
                                @Valid @RequestBody MovieUpsertRequest req) {
        return Result.success(movieService.update(id, req));
    }

    @PatchMapping("/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @RequestParam Integer status) {
        movieService.updateStatus(id, status);
        return Result.success();
    }
}
```

- [ ] **步骤 4：创建 AdminCinemaController.java**

```java
package com.ticketcloud.movie.controller.admin;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.mapper.CinemaMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/cinema")
public class AdminCinemaController {

    private final CinemaMapper cinemaMapper;

    public AdminCinemaController(CinemaMapper cinemaMapper) {
        this.cinemaMapper = cinemaMapper;
    }

    @GetMapping("/list")
    public Result<List<Cinema>> list() {
        return Result.success(cinemaMapper.selectList(
                Wrappers.<Cinema>lambdaQuery().orderByAsc(Cinema::getId)));
    }
}
```

- [ ] **步骤 5：编译验证**

```bash
mvn -q -pl ticket-movie-service -am -DskipTests compile
```

预期：BUILD SUCCESS。

---

### 任务 12：场次管理接口与座位生成

**文件：**
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/dto/ScheduleUpsertRequest.java`
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/dto/AdminScheduleView.java`
- 创建：`ticket-movie-service/src/main/java/com/ticketcloud/movie/controller/admin/AdminScheduleController.java`
- 修改：`ticket-movie-service/src/main/java/com/ticketcloud/movie/service/ScheduleService.java`
- 修改：`ticket-movie-service/src/test/java/com/ticketcloud/movie/service/ScheduleServiceTest.java`

- [ ] **步骤 1：创建 ScheduleUpsertRequest.java**

```java
package com.ticketcloud.movie.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class ScheduleUpsertRequest {

    @NotNull(message = "影片不能为空")
    private Long movieId;

    @NotNull(message = "影院不能为空")
    private Long cinemaId;

    @NotBlank(message = "影厅不能为空")
    @Size(max = 64, message = "影厅最多 64 字")
    private String hallName;

    @NotNull(message = "开始时间不能为空")
    private LocalDateTime startTime;

    @NotNull(message = "结束时间不能为空")
    private LocalDateTime endTime;

    @NotNull(message = "票价不能为空")
    @DecimalMin(value = "0.00", message = "票价不能为负数")
    private BigDecimal price;

    @NotNull(message = "状态不能为空")
    @Min(value = 0, message = "状态只能是 0 或 1")
    @Max(value = 1, message = "状态只能是 0 或 1")
    private Integer status;

    public Long getMovieId() { return movieId; }
    public void setMovieId(Long movieId) { this.movieId = movieId; }
    public Long getCinemaId() { return cinemaId; }
    public void setCinemaId(Long cinemaId) { this.cinemaId = cinemaId; }
    public String getHallName() { return hallName; }
    public void setHallName(String hallName) { this.hallName = hallName; }
    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
```

- [ ] **步骤 2：创建 AdminScheduleView.java**

```java
package com.ticketcloud.movie.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class AdminScheduleView {

    private Long id;
    private Long movieId;
    private String movieTitle;
    private Long cinemaId;
    private String cinemaName;
    private String hallName;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private BigDecimal price;
    private Integer status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getMovieId() { return movieId; }
    public void setMovieId(Long movieId) { this.movieId = movieId; }
    public String getMovieTitle() { return movieTitle; }
    public void setMovieTitle(String movieTitle) { this.movieTitle = movieTitle; }
    public Long getCinemaId() { return cinemaId; }
    public void setCinemaId(Long cinemaId) { this.cinemaId = cinemaId; }
    public String getCinemaName() { return cinemaName; }
    public void setCinemaName(String cinemaName) { this.cinemaName = cinemaName; }
    public String getHallName() { return hallName; }
    public void setHallName(String hallName) { this.hallName = hallName; }
    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
```

- [ ] **步骤 3：ScheduleService 构造器注入 SeatInitClient 并增加管理方法**

字段区加入：

```java
    private final SeatInitClient seatInitClient;
```

构造器改为：

```java
    public ScheduleService(ScheduleMapper scheduleMapper,
                           MovieMapper movieMapper,
                           CinemaMapper cinemaMapper,
                           SeatInitClient seatInitClient) {
        this.scheduleMapper = scheduleMapper;
        this.movieMapper = movieMapper;
        this.cinemaMapper = cinemaMapper;
        this.seatInitClient = seatInitClient;
    }
```

import 区加入：

```java
import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.client.SeatInitClient;
import com.ticketcloud.movie.dto.AdminScheduleView;
import com.ticketcloud.movie.dto.ScheduleUpsertRequest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
```

在 `detailBlocked` 之前加入：

```java
    public List<AdminScheduleView> listAll(Long movieId, LocalDate date, Integer status) {
        List<Schedule> schedules = scheduleMapper.selectList(
                Wrappers.<Schedule>lambdaQuery()
                        .eq(movieId != null, Schedule::getMovieId, movieId)
                        .eq(status != null, Schedule::getStatus, status)
                        .ge(date != null, Schedule::getStartTime,
                                date == null ? null : date.atStartOfDay())
                        .lt(date != null, Schedule::getStartTime,
                                date == null ? null : date.plusDays(1).atStartOfDay())
                        .orderByDesc(Schedule::getStartTime));

        if (schedules.isEmpty()) {
            return List.of();
        }

        Set<Long> movieIds = schedules.stream().map(Schedule::getMovieId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> cinemaIds = schedules.stream().map(Schedule::getCinemaId)
                .filter(Objects::nonNull).collect(Collectors.toSet());

        Map<Long, Movie> movies = movieIds.isEmpty() ? Map.of()
                : movieMapper.selectBatchIds(movieIds).stream()
                .collect(Collectors.toMap(Movie::getId, Function.identity()));
        Map<Long, Cinema> cinemas = cinemaIds.isEmpty() ? Map.of()
                : cinemaMapper.selectBatchIds(cinemaIds).stream()
                .collect(Collectors.toMap(Cinema::getId, Function.identity()));

        return schedules.stream().map(s -> {
            AdminScheduleView v = new AdminScheduleView();
            v.setId(s.getId());
            v.setMovieId(s.getMovieId());
            v.setCinemaId(s.getCinemaId());
            v.setHallName(s.getHallName());
            v.setStartTime(s.getStartTime());
            v.setEndTime(s.getEndTime());
            v.setPrice(s.getPrice());
            v.setStatus(s.getStatus());
            Movie movie = movies.get(s.getMovieId());
            if (movie != null) {
                v.setMovieTitle(movie.getTitle());
            }
            Cinema cinema = cinemas.get(s.getCinemaId());
            if (cinema != null) {
                v.setCinemaName(cinema.getName());
            }
            return v;
        }).toList();
    }

    @Transactional
    public Schedule create(ScheduleUpsertRequest req) {
        validate(req);

        Schedule schedule = new Schedule();
        apply(schedule, req);
        scheduleMapper.insert(schedule);

        try {
            Result<Integer> result = seatInitClient.init(Map.of(
                    "scheduleId", schedule.getId(),
                    "rows", 6,
                    "cols", 8));
            if (result == null || result.getCode() != ResultCode.SUCCESS.getCode()
                    || result.getData() == null || result.getData() <= 0) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "座位初始化失败，场次已回滚");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "座位初始化异常，场次已回滚");
        }

        return schedule;
    }

    public Schedule update(Long id, ScheduleUpsertRequest req) {
        validate(req);
        Schedule schedule = scheduleMapper.selectById(id);
        if (schedule == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }
        apply(schedule, req);
        scheduleMapper.updateById(schedule);
        return schedule;
    }

    public void updateStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "状态只能是 0 或 1");
        }
        Schedule schedule = scheduleMapper.selectById(id);
        if (schedule == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }
        schedule.setStatus(status);
        scheduleMapper.updateById(schedule);
    }

    private void validate(ScheduleUpsertRequest req) {
        if (!req.getEndTime().isAfter(req.getStartTime())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
        if (movieMapper.selectById(req.getMovieId()) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影片不存在");
        }
        if (cinemaMapper.selectById(req.getCinemaId()) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影院不存在");
        }
    }

    private void apply(Schedule schedule, ScheduleUpsertRequest req) {
        schedule.setMovieId(req.getMovieId());
        schedule.setCinemaId(req.getCinemaId());
        schedule.setHallName(req.getHallName().trim());
        schedule.setStartTime(req.getStartTime());
        schedule.setEndTime(req.getEndTime());
        schedule.setPrice(req.getPrice());
        schedule.setStatus(req.getStatus());
    }
```

- [ ] **步骤 4：创建 AdminScheduleController.java**

```java
package com.ticketcloud.movie.controller.admin;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.AdminScheduleView;
import com.ticketcloud.movie.dto.ScheduleUpsertRequest;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.service.ScheduleService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/admin/schedule")
public class AdminScheduleController {

    private final ScheduleService scheduleService;

    public AdminScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping("/list")
    public Result<List<AdminScheduleView>> list(
            @RequestParam(required = false) Long movieId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer status) {
        return Result.success(scheduleService.listAll(movieId, date, status));
    }

    @PostMapping
    public Result<Schedule> create(@Valid @RequestBody ScheduleUpsertRequest req) {
        return Result.success(scheduleService.create(req));
    }

    @PutMapping("/{id}")
    public Result<Schedule> update(@PathVariable Long id,
                                   @Valid @RequestBody ScheduleUpsertRequest req) {
        return Result.success(scheduleService.update(id, req));
    }

    @PatchMapping("/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @RequestParam Integer status) {
        scheduleService.updateStatus(id, status);
        return Result.success();
    }
}
```

- [ ] **步骤 5：更新 ScheduleServiceTest**

`setUp` 改为：

```java
        scheduleMapper = mock(ScheduleMapper.class);
        movieMapper = mock(MovieMapper.class);
        cinemaMapper = mock(CinemaMapper.class);
        seatInitClient = mock(SeatInitClient.class);
        scheduleService = new ScheduleService(
                scheduleMapper, movieMapper, cinemaMapper, seatInitClient);
```

字段区加入 `private SeatInitClient seatInitClient;`，import 区加入：

```java
import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.client.SeatInitClient;
import com.ticketcloud.movie.dto.ScheduleUpsertRequest;
import java.time.LocalDate;
```

新增测试：

```java
    @Test
    void create_schedule_calls_seat_init() {
        Movie movie = new Movie();
        movie.setId(1L);
        Cinema cinema = new Cinema();
        cinema.setId(1L);
        when(movieMapper.selectById(1L)).thenReturn(movie);
        when(cinemaMapper.selectById(1L)).thenReturn(cinema);
        doAnswer(inv -> {
            Schedule saved = inv.getArgument(0);
            saved.setId(100L);
            return 1;
        }).when(scheduleMapper).insert(any(Schedule.class));
        // Map.of 不接受 null key，mock 的 insert 必须回填 id
        when(seatInitClient.init(any())).thenReturn(Result.success(48));

        ScheduleUpsertRequest req = new ScheduleUpsertRequest();
        req.setMovieId(1L);
        req.setCinemaId(1L);
        req.setHallName("1 号厅");
        req.setStartTime(LocalDateTime.of(2026, 12, 1, 10, 0));
        req.setEndTime(LocalDateTime.of(2026, 12, 1, 12, 0));
        req.setPrice(new BigDecimal("45.00"));
        req.setStatus(1);

        assertDoesNotThrow(() -> scheduleService.create(req));
        verify(seatInitClient).init(any());
    }

    @Test
    void create_schedule_rejects_end_before_start() {
        ScheduleUpsertRequest req = new ScheduleUpsertRequest();
        req.setMovieId(1L);
        req.setCinemaId(1L);
        req.setHallName("1 号厅");
        req.setStartTime(LocalDateTime.of(2026, 12, 1, 12, 0));
        req.setEndTime(LocalDateTime.of(2026, 12, 1, 10, 0));
        req.setPrice(new BigDecimal("45.00"));
        req.setStatus(1);

        assertThrows(BusinessException.class, () -> scheduleService.create(req));
        verify(seatInitClient, never()).init(any());
    }

    @Test
    void list_all_filters_by_movie_and_date() {
        when(scheduleMapper.selectList(any())).thenReturn(List.of());

        var list = scheduleService.listAll(1L, LocalDate.of(2026, 12, 1), 1);

        assertNotNull(list);
        assertTrue(list.isEmpty());
    }
```

- [ ] **步骤 6：运行 movie-service 测试**

```bash
mvn -q -pl ticket-movie-service -am test
```

预期：BUILD SUCCESS。

---

## 阶段四：前端 TS→JS 迁移

> **转换通用规则**（适用于本阶段所有文件，不再重复）：
>
> | TypeScript | JavaScript |
> |---|---|
> | `<script setup lang="ts">` | `<script setup>` |
> | `import type { X } from '...'` | 删除整行 |
> | `import { a, type B } from '...'` | `import { a } from '...'` |
> | `function f(x: string): void {}` | `function f(x) {}` |
> | `const x: T = ...` | `const x = ...` |
> | `ref<T>(...)` / `computed<T>(...)` / `shallowRef<T>(...)` | 去掉 `<T>` |
> | `http.get<T>(url)` / `http.post<T>(url, body)` | 去掉 `<T>` |
> | `x as T` / `x!` | 删除 `as T` / `!` |
> | `interface X {}` / `type X = ...` | 删除整段 |
> | `(seat): seat is SeatView =>` | `(seat) =>` |
> | `Record<K, V>`、`Array<T>`、`Promise<T>` | 去掉类型参数 |
> | `withDefaults(defineProps<{...}>(), {...})` | 见下方「运行时 props」 |
> | `defineProps<{...}>()` | `defineProps({ ... })`，类型用 `{ type: X, required: true }` |
> | `defineEmits<{ a: []; b: [p: T] }>()` | `defineEmits(['a', 'b'])` |
>
> **运行时 props 示例：**
>
> ```js
> // 类型写法
> const props = withDefaults(defineProps<{
>   expireAt?: string | null
>   prefix?: string
>   compact?: boolean
> }>(), { expireAt: null, prefix: '', compact: false })
>
> // JS 写法
> const props = defineProps({
>   expireAt: { type: String, default: null },
>   prefix: { type: String, default: '' },
>   compact: { type: Boolean, default: false },
> })
> ```
>
> Object 类型 prop 用 `{ type: Object, required: true }`；Array 用 `{ type: Array, required: true }`；Number 用 `{ type: Number, required: true }`。

### 任务 13：构建脚本预处理

**文件：**
- 修改：`frontend/package.json`

- [ ] **步骤 1：把 build 改为纯 Vite 构建**

```json
  "scripts": {
    "dev": "vite",
    "build": "vite build",
    "preview": "vite preview",
    "typecheck": "vue-tsc --noEmit"
  },
```

- [ ] **步骤 2：确认当前构建通过**

```bash
cd frontend && npm run build
```

预期：构建成功（此时仍是 TS）。

---

### 任务 14：转换 api 层

**文件：**
- 重命名：`src/api/request.ts` → `src/api/request.js`
- 重命名：`src/api/auth.ts` → `src/api/auth.js`
- 重命名：`src/api/movies.ts` → `src/api/movies.js`
- 重命名：`src/api/orders.ts` → `src/api/orders.js`
- 重命名：`src/api/payment.ts` → `src/api/payment.js`
- 重命名：`src/api/schedules.ts` → `src/api/schedules.js`
- 重命名：`src/api/seats.ts` → `src/api/seats.js`
- 重命名：`src/api/tickets.ts` → `src/api/tickets.js`

- [ ] **步骤 1：request.js 移除类型并新增 put/patch**

完整替换为：

```js
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { readString, removeKey, STORAGE_KEYS } from '@/utils/storage'
import { redirectToLogin } from '@/utils/navigation'

export class ApiError extends Error {
  constructor(code, message, httpStatus) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
  }
}

const DEFAULT_MESSAGES = {
  400: '请求参数有误',
  401: '登录已过期，请重新登录',
  403: '无权访问',
  404: '资源不存在',
  409: '数据冲突，请重试',
  429: '请求过于频繁，请稍后再试',
  500: '系统繁忙，请稍后重试',
}

const instance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  timeout: 10_000,
})

instance.interceptors.request.use((config) => {
  const token = readString(STORAGE_KEYS.token)
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

let redirecting = false

function onUnauthorized(message, config, httpStatus) {
  removeKey(STORAGE_KEYS.token)
  removeKey(STORAGE_KEYS.user)
  window.dispatchEvent(new Event('tc:unauthorized'))

  const path = window.location.pathname
  const alreadyOnAuthPage = path.startsWith('/login') || path.startsWith('/register')

  if (!config.skipAuthRedirect && !alreadyOnAuthPage && !redirecting) {
    redirecting = true
    ElMessage.warning('登录已过期，请重新登录')
    redirectToLogin(path + window.location.search)
    window.setTimeout(() => {
      redirecting = false
    }, 1000)
  }

  return Promise.reject(new ApiError(401, message || '登录已过期', httpStatus))
}

function handleFailure(code, message, config, httpStatus) {
  if (code === 401 && !config.skipAuthRedirect) {
    return onUnauthorized(message, config, httpStatus)
  }

  const err = new ApiError(code, message || DEFAULT_MESSAGES[code] || '操作失败', httpStatus)

  if (!config.silent && code !== 409) {
    ElMessage.error(err.message)
  }

  return Promise.reject(err)
}

instance.interceptors.response.use(
  (response) => {
    const config = response.config
    const body = response.data

    if (!body || typeof body !== 'object' || typeof body.code !== 'number') {
      return handleFailure(500, '服务返回了无法识别的数据', config)
    }

    if (body.code === 200) {
      return body.data
    }

    return handleFailure(body.code, body.message, config)
  },
  (error) => {
    const config = error.config ?? {}

    if (!error.response) {
      const message =
        error.code === 'ECONNABORTED'
          ? '请求超时，请稍后重试'
          : '无法连接服务器，请确认后端服务已启动'
      const err = new ApiError(0, message)
      if (!config.silent) ElMessage.error(message)
      return Promise.reject(err)
    }

    const status = error.response.status
    const body = error.response.data
    const code = typeof body?.code === 'number' ? body.code : status
    const message = body?.message || `请求失败（HTTP ${status}）`

    return handleFailure(code, message, config, status)
  },
)

export function request(config) {
  return instance.request(config)
}

export const http = {
  get(url, config) {
    return request({ ...config, method: 'GET', url })
  },
  post(url, data, config) {
    return request({ ...config, method: 'POST', url, data })
  },
  put(url, data, config) {
    return request({ ...config, method: 'PUT', url, data })
  },
  patch(url, data, config) {
    return request({ ...config, method: 'PATCH', url, data })
  },
}
```

- [ ] **步骤 2：其余 7 个 api 文件按通用规则转换**

逐一删除 `import type`、泛型、参数与返回类型。以 `auth.js` 为例：

```js
import { http } from './request'

export function login(payload) {
  return http.post('/user/login', payload, {
    skipAuthRedirect: true,
    silent: true,
  })
}

export function register(payload) {
  return http.post('/user/register', payload, { silent: true })
}

export function getProfile() {
  return http.get('/user/profile')
}
```

`movies.js`：

```js
import { http } from './request'

export function listMovies() {
  return http.get('/movie/list')
}

export function getMovie(id) {
  return http.get(`/movie/${id}`)
}
```

`orders.js`：

```js
import { http } from './request'

export function createOrder(payload) {
  return http.post('/order', payload, { timeout: 20_000 })
}

export function getOrder(orderNo, silent = false) {
  return http.get(`/order/${encodeURIComponent(orderNo)}`, { silent })
}

export function listMyOrders() {
  return http.get('/order/my')
}

export function cancelOrder(orderNo) {
  return http.post(`/order/${encodeURIComponent(orderNo)}/cancel`)
}
```

`payment.js`：

```js
import { http } from './request'

export function prepay(payload) {
  return http.post('/payment/prepay', payload, { timeout: 20_000 })
}

export function getPayment(paymentNo) {
  return http.get(`/payment/${encodeURIComponent(paymentNo)}`, { silent: true })
}

export function simulatePay(paymentNo) {
  return http.post(`/payment/mock/${encodeURIComponent(paymentNo)}/pay`, {}, {
    timeout: 20_000,
  })
}
```

`schedules.js`：

```js
import { http } from './request'

export function listSchedules(movieId) {
  return http.get('/schedule/list', { params: { movieId } })
}

export function getSchedule(scheduleId, silent = false) {
  return http.get(`/schedule/${scheduleId}`, { silent })
}
```

`seats.js`：

```js
import { http } from './request'

export function getSeatMap(scheduleId, silent = false) {
  return http.get(`/seat/map/${scheduleId}`, { silent })
}
```

`tickets.js`：

```js
import { http } from './request'

export function getMyTickets() {
  return http.get('/order/tickets/my')
}

export function getOrderTickets(orderNo) {
  return http.get(`/order/${encodeURIComponent(orderNo)}/tickets`)
}
```

- [ ] **步骤 3：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 15：转换 utils

**文件：**
- 重命名并转换：`src/utils/format.ts`
- 重命名并转换：`src/utils/navigation.ts`
- 重命名并转换：`src/utils/status.ts`
- 重命名并转换：`src/utils/storage.ts`
- 重命名并转换：`src/utils/token.ts`
- 重命名并转换：`src/utils/validation.ts`

- [ ] **步骤 1：逐个删除类型**

具体位置：

- `format.js`：删除所有参数与返回类型（`value: number | string | null | undefined`、`iso: string | null | undefined`、`minutes: number | null | undefined`、`rowNo: number, colNo: number`、返回 `: string`）。
- `navigation.js`：删除 `import type { Router }`；`let routerRef = null`；`setRouter(router)`；`isSafeRedirect(path)` 改为：

```js
export function isSafeRedirect(path) {
  return typeof path === 'string' && path.startsWith('/') && !path.startsWith('//')
}
```

`redirectToLogin(redirect)` 去掉类型。
- `status.js`：删除 type import；删除 `TagType` 与 `StatusMeta` 定义；`ORDER_STATUS_META` 去掉类型；`orderStatusMeta(status)` 内 `ORDER_STATUS_META[status]`；`SEAT_STATUS_META` 去掉 `Record` 类型。
- `storage.js`：`STORAGE_KEYS` 去掉 `as const`；`readJson(key)` 去掉泛型与 `as T`。
- `token.js`：删除 `JwtPayload` 接口；`parseJwt(token)` 去掉返回类型与 `as JwtPayload`；`isTokenExpired(token, bufferSeconds = 30)`。
- `validation.js`：删除参数与返回类型。

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 16：转换 stores（同时接入 permissions）

**文件：**
- 重命名并转换：`src/stores/auth.ts` → `src/stores/auth.js`
- 重命名并转换：`src/stores/scheduleCache.ts` → `src/stores/scheduleCache.js`

- [ ] **步骤 1：auth.js 完整替换**

```js
import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as authApi from '@/api/auth'
import {
  readJson,
  readString,
  removeKey,
  STORAGE_KEYS,
  writeJson,
  writeString,
} from '@/utils/storage'
import { isTokenExpired } from '@/utils/token'

export const useAuthStore = defineStore('auth', () => {
  const token = ref(readString(STORAGE_KEYS.token))
  const user = ref(readJson(STORAGE_KEYS.user))
  const profile = ref(null)

  let profilePromise = null

  const isLoggedIn = computed(
    () => !!token.value && !isTokenExpired(token.value),
  )

  const displayName = computed(
    () =>
      profile.value?.nickname ||
      user.value?.nickname ||
      user.value?.username ||
      '',
  )

  const roles = computed(() => user.value?.roles ?? [])
  const permissions = computed(() => user.value?.permissions ?? [])
  const hasAdminAccess = computed(() => permissions.value.length > 0)

  function can(permission) {
    return permissions.value.includes(permission)
  }

  function persist() {
    if (token.value) {
      writeString(STORAGE_KEYS.token, token.value)
    } else {
      removeKey(STORAGE_KEYS.token)
    }

    if (user.value) {
      writeJson(STORAGE_KEYS.user, user.value)
    } else {
      removeKey(STORAGE_KEYS.user)
    }
  }

  async function login(payload) {
    const data = await authApi.login(payload)
    token.value = data.token
    user.value = {
      userId: data.userId,
      username: data.username,
      nickname: data.nickname,
      roles: data.roles ?? [],
      permissions: data.permissions ?? [],
    }
    profile.value = null
    persist()
    return data
  }

  async function registerAndLogin(payload) {
    await authApi.register(payload)
    return login({ username: payload.username, password: payload.password })
  }

  async function fetchProfile(force = false) {
    if (!force && profile.value) return profile.value
    if (profilePromise) return profilePromise

    profilePromise = authApi
      .getProfile()
      .then((data) => {
        profile.value = data
        return data
      })
      .finally(() => {
        profilePromise = null
      })

    return profilePromise
  }

  function clearSession() {
    token.value = null
    user.value = null
    profile.value = null
    removeKey(STORAGE_KEYS.token)
    removeKey(STORAGE_KEYS.user)
  }

  function logout() {
    clearSession()
  }

  return {
    token,
    user,
    profile,
    isLoggedIn,
    displayName,
    roles,
    permissions,
    hasAdminAccess,
    can,
    login,
    registerAndLogin,
    fetchProfile,
    clearSession,
    logout,
  }
})
```

- [ ] **步骤 2：scheduleCache.js 按规则转换**

删除 type import、`reactive<Record<...>>` 的泛型、`new Map<string, Promise<unknown>>()` 的泛型、函数参数与返回类型、`inflight.get(key) as Promise<...>` 的断言。转换后关键片段：

```js
export const useScheduleCacheStore = defineStore('scheduleCache', () => {
  const schedules = reactive({})
  const seatMaps = reactive({})
  const loadedAt = reactive({})
  const inflight = new Map()

  async function fetchSchedule(scheduleId, force = false) {
    const key = `schedule:${scheduleId}`
    if (!force && isFresh(key) && schedules[scheduleId]) {
      return schedules[scheduleId]
    }
    const running = inflight.get(key)
    if (running) return running
    // ...其余逻辑不变
  }
})
```

- [ ] **步骤 3：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 17：转换 composables

**文件：**
- 重命名并转换：`src/composables/useAsync.ts`
- 重命名并转换：`src/composables/useCancelOrder.ts`
- 重命名并转换：`src/composables/useCountdown.ts`
- 重命名并转换：`src/composables/useOrderView.ts`
- 重命名并转换：`src/composables/useSeatGrid.ts`
- 重命名并转换：`src/composables/useTicketView.ts`

- [ ] **步骤 1：按通用规则删除类型**

重点：

- `useAsync.js`：`export function useAsync(loader, immediate = true)`；`shallowRef(null)`；`ref(null)`；`ref(false)`；删除返回值类型与 `new ApiError(...)` 后的类型断言。
- `useCancelOrder.js`：`ref(null)`；参数与返回类型删除。
- `useCountdown.js`：`source` 与 `onExpire` 参数无类型；`let timer = null`；`let fired = false`；`pad = (n) => ...`；删除所有 `: void` / `: boolean` / `: number`。
- `useOrderView.js`：删除两个 type import；`shallowRef([])`；`ref(false)`；`build(orders)`；`orders.map(async (order) => {`；`new Map(...)` 无泛型。
- `useSeatGrid.js`：删除 `type Ref` 与类型 import；签名改为 `useSeatGrid(seatMap, unitPrice, maxSeats = 6)`；`ref([])`；`new Map()`；`computed(() => ...)`；`(seat) => !!seat`；`toggle(seat)` 返回普通对象。
- `useTicketView.js`：删除 type import；`shallowRef([])`；`new Map()`；`new Set(...)`；去掉 `Map<number, ...>` 泛型。

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 18：转换 router

**文件：**
- 重命名并转换：`src/router/index.ts` → `src/router/index.js`

- [ ] **步骤 1：删除类型与模块增强，加入后台路由与守卫**

完整替换为：

```js
import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { isSafeRedirect } from '@/utils/navigation'
import { isTokenExpired } from '@/utils/token'

const routes = [
  {
    path: '/',
    component: () => import('@/layouts/MainLayout.vue'),
    children: [
      {
        path: '',
        name: 'movie-list',
        component: () => import('@/views/movie/MovieListView.vue'),
        meta: { title: '正在热映' },
      },
      {
        path: 'movies/:id(\\d+)',
        name: 'movie-detail',
        component: () => import('@/views/movie/MovieDetailView.vue'),
        meta: { title: '影片详情' },
      },
      {
        path: 'schedules/:id(\\d+)/seats',
        name: 'seat-select',
        component: () => import('@/views/seat/SeatSelectView.vue'),
        meta: { requiresAuth: true, title: '选座' },
      },
      {
        path: 'orders',
        name: 'order-list',
        component: () => import('@/views/order/OrderListView.vue'),
        meta: { requiresAuth: true, title: '我的订单' },
      },
      {
        path: 'orders/:orderNo',
        name: 'order-detail',
        component: () => import('@/views/order/OrderDetailView.vue'),
        meta: { requiresAuth: true, title: '订单详情' },
      },
      {
        path: 'orders/:orderNo/pay',
        name: 'payment',
        component: () => import('@/views/order/PaymentView.vue'),
        meta: { requiresAuth: true, title: '支付' },
      },
      {
        path: 'tickets',
        name: 'ticket-list',
        component: () => import('@/views/ticket/TicketListView.vue'),
        meta: { requiresAuth: true, title: '我的票夹' },
      },
      {
        path: 'profile',
        name: 'profile',
        component: () => import('@/views/user/ProfileView.vue'),
        meta: { requiresAuth: true, title: '个人中心' },
      },
      {
        path: ':pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/NotFoundView.vue'),
        meta: { title: '页面不存在' },
      },
    ],
  },
  {
    path: '/',
    component: () => import('@/layouts/AuthLayout.vue'),
    children: [
      {
        path: 'login',
        name: 'login',
        component: () => import('@/views/auth/LoginView.vue'),
        meta: { guestOnly: true, title: '登录' },
      },
      {
        path: 'register',
        name: 'register',
        component: () => import('@/views/auth/RegisterView.vue'),
        meta: { guestOnly: true, title: '注册' },
      },
    ],
  },
  {
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    meta: { requiresAuth: true, requiresAdmin: true },
    children: [
      {
        path: 'movies',
        name: 'admin-movies',
        component: () => import('@/views/admin/AdminMovieView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'movie:read',
          title: '影片管理',
        },
      },
      {
        path: 'schedules',
        name: 'admin-schedules',
        component: () => import('@/views/admin/AdminScheduleView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'schedule:read',
          title: '排片管理',
        },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: () => import('@/views/admin/AdminUserRoleView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'rbac:read',
          title: '用户角色',
        },
      },
    ],
  },
]

const ADMIN_HOME = [
  { path: '/admin/movies', perm: 'movie:read' },
  { path: '/admin/schedules', perm: 'schedule:read' },
  { path: '/admin/users', perm: 'rbac:read' },
]

function firstAdminPath(auth) {
  return ADMIN_HOME.find((item) => auth.can(item.perm))?.path ?? null
}

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition ?? { top: 0 }
  },
})

router.beforeEach((to) => {
  const auth = useAuthStore()

  document.title = to.meta.title
    ? `${to.meta.title} - Ticket Cloud`
    : 'Ticket Cloud'

  if (to.meta.requiresAuth) {
    if (!auth.token) {
      return {
        name: 'login',
        query: { redirect: to.fullPath },
      }
    }
    if (isTokenExpired(auth.token)) {
      auth.clearSession()
      ElMessage.warning('登录已过期，请重新登录')
      return {
        name: 'login',
        query: { redirect: to.fullPath },
      }
    }
  }

  if (to.meta.requiresAdmin) {
    if (!auth.hasAdminAccess) {
      ElMessage.error('没有管理员权限')
      return { name: 'movie-list' }
    }

    if (to.path === '/admin') {
      const path = firstAdminPath(auth)
      return path ? { path } : { name: 'movie-list' }
    }

    if (to.meta.perm && !auth.can(to.meta.perm)) {
      ElMessage.error('没有权限')
      return { name: 'movie-list' }
    }
  }

  if (to.meta.guestOnly && auth.isLoggedIn) {
    return isSafeRedirect(to.query.redirect)
      ? { path: to.query.redirect }
      : { name: 'movie-list' }
  }

  return true
})

export default router
```

- [ ] **步骤 2：构建验证**

此时 `AdminLayout.vue` 和三个管理页还不存在，构建会失败。先创建占位文件（下一任务补全），或者把本步骤放到任务 25 之后再验证。计划采用后者：本任务先做语法转换，构建验证推迟到任务 25 完成。

---

### 任务 19：转换 App 与 common / movie 组件

**文件（9 个）：**
- `src/App.vue`
- `src/components/common/AppHeader.vue`
- `src/components/common/CountdownTimer.vue`
- `src/components/common/EmptyState.vue`
- `src/components/common/OrderStatusTag.vue`
- `src/components/common/PageError.vue`
- `src/components/common/PageLoading.vue`
- `src/components/movie/MovieCard.vue`
- `src/components/movie/MoviePoster.vue`

- [ ] **步骤 1：逐个转换**

- `App.vue`：只删 `lang="ts"`。
- `AppHeader.vue`：删除函数参数与返回类型；`handleCommand(command)`、`navigate(path)`、`goLogin()`、`goRegister()`。
- `CountdownTimer.vue`：

```vue
<script setup>
import { useCountdown } from '@/composables/useCountdown'

const props = defineProps({
  expireAt: { type: String, default: null },
  prefix: { type: String, default: '' },
  compact: { type: Boolean, default: false },
})

const emit = defineEmits(['expire'])

const { text, urgent, expired } = useCountdown(
  () => props.expireAt,
  () => emit('expire'),
)
</script>
```

- `EmptyState.vue`：

```vue
<script setup>
defineProps({
  description: { type: String, default: '这里还没有内容' },
  actionText: { type: String, default: '' },
})

defineEmits(['action'])
</script>
```

- `OrderStatusTag.vue`：

```vue
<script setup>
import { computed } from 'vue'
import { orderStatusMeta } from '@/utils/status'

const props = defineProps({ status: { type: String, required: true } })

const meta = computed(() => orderStatusMeta(props.status))
</script>
```

- `PageError.vue`：

```vue
<script setup>
defineProps({
  message: { type: String, default: '加载失败，请稍后重试' },
  retryText: { type: String, default: '重新加载' },
})

defineEmits(['retry'])
</script>
```

- `PageLoading.vue`：

```vue
<script setup>
defineProps({
  variant: { type: String, default: 'list' },
  rows: { type: Number, default: 4 },
})
</script>
```

- `MovieCard.vue`：

```vue
<script setup>
import { formatDuration, releaseYear } from '@/utils/format'
import MoviePoster from './MoviePoster.vue'

defineProps({ movie: { type: Object, required: true } })
</script>
```

- `MoviePoster.vue`：

```vue
<script setup>
import { computed } from 'vue'

const props = defineProps({
  id: { type: Number, required: true },
  title: { type: String, required: true },
  rating: { type: Number, default: null },
  variant: { type: String, default: 'card' },
})

const PALETTES = [
  ['#1b2a4a', '#3f6fb5'],
  ['#3b1f2b', '#b5476b'],
  ['#1f3b33', '#3f9c78'],
  ['#3a2a12', '#c98a2e'],
  ['#241f3f', '#7b63d6'],
  ['#16333d', '#3e93a8'],
]

const palette = computed(() => PALETTES[props.id % PALETTES.length])
const style = computed(() => ({
  background: `linear-gradient(145deg, ${palette.value[0]}, ${palette.value[1]})`,
}))
const initial = computed(() => props.title.slice(0, 1))
</script>
```

- [ ] **步骤 2：创建四个管理组件占位文件**

任务 18 的 router 已经引用这些文件，先创建占位避免构建失败；任务 26~29 会用完整实现覆盖：

```bash
mkdir -p src/views/admin
```

四个文件内容均为：

```vue
<script setup>
</script>

<template>
  <div />
</template>
```

路径：

- `src/layouts/AdminLayout.vue`
- `src/views/admin/AdminMovieView.vue`
- `src/views/admin/AdminScheduleView.vue`
- `src/views/admin/AdminUserRoleView.vue`

- [ ] **步骤 3：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 20：转换 order / schedule / seat / ticket 组件

**文件（7 个）：**
- `src/components/order/OrderCard.vue`
- `src/components/order/OrderStatusSteps.vue`
- `src/components/schedule/ScheduleDateGroup.vue`
- `src/components/schedule/ScheduleItem.vue`
- `src/components/seat/SeatMap.vue`
- `src/components/seat/SeatSummaryBar.vue`
- `src/components/ticket/TicketCard.vue`

- [ ] **步骤 1：逐个转换**

- `OrderCard.vue`：

```vue
<script setup>
import { computed } from 'vue'
import { formatDateTime, formatMoney } from '@/utils/format'
import OrderStatusTag from '@/components/common/OrderStatusTag.vue'
import CountdownTimer from '@/components/common/CountdownTimer.vue'

const props = defineProps({
  view: { type: Object, required: true },
  canceling: { type: Boolean, default: false },
})

const emit = defineEmits(['expire', 'cancel'])

const isPending = computed(() => props.view.order.status === 'PENDING_PAYMENT')

const title = computed(
  () => props.view.schedule?.movieTitle || `订单 ${props.view.order.orderNo}`,
)

const seatText = computed(() =>
  props.view.seats.length
    ? props.view.seats.map((seat) => seat.label).join('、')
    : '座位信息不可用',
)

const amountLabel = computed(() => {
  switch (props.view.order.status) {
    case 'PENDING_PAYMENT':
      return '应付金额'
    case 'PAID':
    case 'COMPLETED':
      return '实付金额'
    case 'REFUNDED':
      return '退款金额'
    default:
      return '订单金额'
  }
})
</script>
```

- `OrderStatusSteps.vue`：

```vue
<script setup>
import { computed } from 'vue'

const props = defineProps({ status: { type: String, required: true } })

const STEP_MAP = {
  PENDING_PAYMENT: 1,
  PAID: 2,
  COMPLETED: 3,
  CANCELLED: 0,
  REFUNDED: 0,
}

const active = computed(() => STEP_MAP[props.status] ?? 0)
const failed = computed(
  () => props.status === 'CANCELLED' || props.status === 'REFUNDED',
)
</script>
```

- `ScheduleDateGroup.vue`：

```vue
<script setup>
import ScheduleItem from './ScheduleItem.vue'

defineProps({
  dateLabel: { type: String, required: true },
  weekday: { type: String, required: true },
  items: { type: Array, required: true },
})

defineEmits(['select'])
</script>
```

- `ScheduleItem.vue`：

```vue
<script setup>
import { formatMoney, formatTime } from '@/utils/format'

defineProps({ detail: { type: Object, required: true } })
defineEmits(['select'])
</script>
```

- `SeatMap.vue`：

```vue
<script setup>
import { SEAT_STATUS_META } from '@/utils/status'

const props = defineProps({
  grid: { type: Array, required: true },
  cols: { type: Number, required: true },
  selectedIds: { type: Array, required: true },
})

const emit = defineEmits(['toggle'])

function isSelected(seat) {
  return props.selectedIds.includes(seat.seatId)
}

function seatClass(seat) {
  return {
    'is-selected': isSelected(seat),
    'is-locked': seat.status === 1,
    'is-sold': seat.status === 2,
  }
}

function seatAria(seat) {
  const status = SEAT_STATUS_META[seat.status]?.label ?? '不可选'
  const selected = isSelected(seat) ? '，已选中' : ''
  return `${seat.rowNo}排${seat.colNo}座，${status}${selected}`
}
</script>
```

- `SeatSummaryBar.vue`：

```vue
<script setup>
import { computed } from 'vue'
import { formatMoney } from '@/utils/format'

const props = defineProps({
  selected: { type: Array, required: true },
  unitPrice: { type: Number, required: true },
  totalCents: { type: Number, required: true },
  disabled: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
})

defineEmits(['submit', 'clear'])

const total = computed(() => formatMoney(props.totalCents / 100))
const labels = computed(() => props.selected.map((seat) => seat.label))
</script>
```

- `TicketCard.vue`：

```vue
<script setup>
import { onMounted, ref } from 'vue'
import QRCode from 'qrcode'
import { formatDateTime, formatMoney } from '@/utils/format'

const props = defineProps({ view: { type: Object, required: true } })

const qrDataUrl = ref('')

const STATUS_LABEL = {
  VALID: '待使用',
  USED: '已使用',
  REFUNDED: '已退票',
}

onMounted(async () => {
  try {
    qrDataUrl.value = await QRCode.toDataURL(props.view.ticket.ticketNo, {
      width: 160,
      margin: 1,
    })
  } catch {
    qrDataUrl.value = ''
  }
})
</script>
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 21：转换布局、认证页与 NotFound

**文件（5 个）：**
- `src/layouts/AuthLayout.vue`
- `src/layouts/MainLayout.vue`
- `src/views/NotFoundView.vue`
- `src/views/auth/LoginView.vue`
- `src/views/auth/RegisterView.vue`

- [ ] **步骤 1：逐个转换**

- `AuthLayout.vue` / `MainLayout.vue` / `NotFoundView.vue`：删除 `lang="ts"` 与 `router` 类型注解。
- `LoginView.vue`：
  - `import { ElMessage, type FormInstance, type FormRules } from 'element-plus'` → `import { ElMessage } from 'element-plus'`
  - `const formRef = ref()`；`const loading = ref(false)`；`const errorMessage = ref('')`
  - `const rules = { ... }`
  - `async function submit()`
  - `const redirect = route.query.redirect`（不转 string）
- `RegisterView.vue`：
  - 同上删除 `FormInstance` / `FormRules`
  - `const formRef = ref()`
  - 两个 validator 改为：

```js
      validator: (_rule, value, callback) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'))
          return
        }
        callback()
      },
```

```js
      validator: (_rule, value, callback) => {
        if (!value || /^1[3-9]\d{9}$/.test(value)) {
          callback()
          return
        }
        callback(new Error('手机号格式不正确'))
      },
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 22：转换业务视图

**文件（8 个）：**
- `src/views/movie/MovieDetailView.vue`
- `src/views/movie/MovieListView.vue`
- `src/views/order/OrderDetailView.vue`
- `src/views/order/OrderListView.vue`
- `src/views/order/PaymentView.vue`
- `src/views/seat/SeatSelectView.vue`
- `src/views/ticket/TicketListView.vue`
- `src/views/user/ProfileView.vue`

- [ ] **步骤 1：逐个删除类型**

重点：

- `MovieDetailView.vue`：删除 type import；`ref(null)`、`ref([])`、`ref(true)`；`function load()`、`selectSchedule(scheduleId)`；`new Map()`；`Promise.allSettled` 不变。
- `MovieListView.vue`：`const keyword = ref('')`；无其他类型。
- `OrderDetailView.vue`：删除 `TicketResponse` / `TicketView` type import；`ref([])`；`computed(() => ...)`；`onExpire()`、`onCancel()`；`watch` 回调无类型。
- `OrderListView.vue`：删除 `OrderStatus` type import；`const tabs = [...]`；`ref('ALL')`；`onExpire()`、`onCancel(orderNo)`。
- `PaymentView.vue`：删除 `OrderResponse`、`ScheduleDetail`、`SeatMapResponse`、`PrepayResult` type import；所有 `ref(null)` / `ref(true)` / `ref('')` / `ref(false)`；`let pollTimer = null`；`function loadOrder(silent = false)`；`startPolling(confirm = true)`；`const tick = async () => {}`；`function onExpire()`。
- `SeatSelectView.vue`：删除类型 import；所有 ref/computed 去泛型；`useSeatGrid(seatMap, unitPrice)`；`onToggle(seat)`；`goPay(orderNo)`；`submit()`；`onPendingExpire()`；`catch` 内 `[] as OrderResponse[]` → `[]`。
- `TicketListView.vue`：无类型。
- `ProfileView.vue`：`async function logout()`。

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

## 阶段五：切换工具链与新后台页面

### 任务 23：移除 TS 工具链并删除 TS 专用文件

> 删除文件已获用户确认。执行前再次确认工作区没有未保存的改动。

**文件：**
- 重命名：`frontend/src/main.ts` → `frontend/src/main.js`
- 重命名：`frontend/vite.config.ts` → `frontend/vite.config.js`
- 修改：`frontend/index.html`
- 修改：`frontend/package.json`
- 删除：`frontend/tsconfig.json`
- 删除：`frontend/src/env.d.ts`
- 删除：`frontend/src/types/api.ts`
- 删除：`frontend/src/types/view.ts`

- [ ] **步骤 1：重命名入口与配置**

```bash
cd frontend
mv src/main.ts src/main.js
mv vite.config.ts vite.config.js
```

- [ ] **步骤 2：更新 index.html**

```html
    <script type="module" src="/src/main.js"></script>
```

- [ ] **步骤 3：删除 TS 专用文件**

```bash
cd frontend
rm tsconfig.json src/env.d.ts src/types/api.ts src/types/view.ts
```

预期：`src/types` 目录变空，可一并删除：

```bash
rmdir src/types 2>/dev/null || true
```

- [ ] **步骤 4：package.json 移除 TS 依赖与脚本**

```json
{
  "name": "ticket-cloud-frontend",
  "private": true,
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "dev": "vite",
    "build": "vite build",
    "preview": "vite preview"
  },
  "dependencies": {
    "@element-plus/icons-vue": "^2.3.2",
    "axios": "^1.20.0",
    "dayjs": "^1.11.23",
    "element-plus": "^2.14.7",
    "pinia": "^3.0.4",
    "qrcode": "^1.5.4",
    "vue": "^3.5.44",
    "vue-router": "^4.6.4"
  },
  "devDependencies": {
    "@vitejs/plugin-vue": "^6.0.10",
    "vite": "^7.3.7"
  }
}
```

- [ ] **步骤 5：重新安装依赖并构建**

```bash
cd frontend
npm install
npm run build
```

预期：BUILD 成功。

- [ ] **步骤 6：全局搜索确认无 TS 残留**

```bash
cd frontend
grep -rn 'lang="ts"' src --include="*.vue" || true
find src -name "*.ts" -o -name "*.d.ts"
grep -rn "import type" src || true
```

预期：三条命令均无输出。

---

### 任务 24：AppHeader 增加后台入口

**文件：**
- 修改：`frontend/src/components/common/AppHeader.vue`

- [ ] **步骤 1：handleCommand 增加 admin 分支**

```js
function handleCommand(command) {
  if (command === 'profile') void router.push('/profile')
  if (command === 'orders') void router.push('/orders')
  if (command === 'tickets') void router.push('/tickets')
  if (command === 'admin') void router.push('/admin')
  if (command === 'logout') {
    auth.logout()
    ElMessage.success('已退出登录')
    void router.push('/')
  }
}
```

- [ ] **步骤 2：桌面下拉菜单增加入口**

在「个人中心」之前加入：

```html
                <el-dropdown-item v-if="auth.hasAdminAccess" command="admin">
                  后台管理
                </el-dropdown-item>
```

- [ ] **步骤 3：移动端抽屉增加入口**

在「个人中心」按钮之前加入：

```html
        <button
          v-if="auth.hasAdminAccess"
          class="drawer-link"
          type="button"
          @click="navigate('/admin')"
        >
          后台管理
        </button>
```

- [ ] **步骤 4：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功（AdminLayout 等仍是占位组件时也通过）。

---

### 任务 25：管理后台 API 模块

**文件：**
- 创建：`frontend/src/api/admin.js`

- [ ] **步骤 1：创建文件**

```js
import { http } from './request'

export function listAllMovies() {
  return http.get('/admin/movie/list')
}

export function createMovie(payload) {
  return http.post('/admin/movie', payload)
}

export function updateMovie(id, payload) {
  return http.put(`/admin/movie/${id}`, payload)
}

export function updateMovieStatus(id, status) {
  return http.patch(`/admin/movie/${id}/status`, null, { params: { status } })
}

export function listCinemas() {
  return http.get('/admin/cinema/list')
}

export function listAdminSchedules(params = {}) {
  return http.get('/admin/schedule/list', { params })
}

export function createSchedule(payload) {
  return http.post('/admin/schedule', payload)
}

export function updateSchedule(id, payload) {
  return http.put(`/admin/schedule/${id}`, payload)
}

export function updateScheduleStatus(id, status) {
  return http.patch(`/admin/schedule/${id}/status`, null, { params: { status } })
}

export function listRoles() {
  return http.get('/admin/role/list')
}

export function listAdminUsers(keyword = '') {
  return http.get('/admin/user/list', {
    params: keyword ? { keyword } : {},
  })
}

export function assignUserRoles(userId, roleCodes) {
  return http.put(`/admin/user/${userId}/roles`, { roleCodes })
}
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 26：AdminLayout

**文件：**
- 创建：`frontend/src/layouts/AdminLayout.vue`（覆盖任务 19 的占位文件）

- [ ] **步骤 1：写入完整组件**

```vue
<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Calendar, Film, User } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const menus = computed(() => {
  const items = [
    { path: '/admin/movies', label: '影片管理', perm: 'movie:read', icon: Film },
    { path: '/admin/schedules', label: '排片管理', perm: 'schedule:read', icon: Calendar },
    { path: '/admin/users', label: '用户角色', perm: 'rbac:read', icon: User },
  ]
  return items.filter((item) => auth.can(item.perm))
})

function logout() {
  auth.logout()
  ElMessage.success('已退出登录')
  void router.push('/login')
}
</script>

<template>
  <div class="admin-shell">
    <aside class="admin-sidebar">
      <div class="admin-brand">
        <span class="brand-name">Ticket Cloud</span>
        <span class="brand-sub">管理后台</span>
      </div>
      <el-menu :default-active="route.path" router class="admin-menu">
        <el-menu-item v-for="item in menus" :key="item.path" :index="item.path">
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </el-menu-item>
      </el-menu>
    </aside>

    <div class="admin-main">
      <header class="admin-header">
        <router-link to="/" class="back-link">返回前台</router-link>
        <div class="admin-user">
          <span class="admin-user-name">{{ auth.displayName }}</span>
          <el-button text @click="logout">退出登录</el-button>
        </div>
      </header>
      <main class="admin-content">
        <router-view />
      </main>
    </div>
  </div>
</template>

<style scoped>
.admin-shell {
  display: flex;
  min-height: 100vh;
  background: var(--tc-bg, #f5f6f8);
}

.admin-sidebar {
  width: 220px;
  flex-shrink: 0;
  background: #14161a;
  color: #fff;
}

.admin-brand {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 24px 20px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.brand-name {
  font-size: 18px;
  font-weight: 800;
}

.brand-sub {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.55);
}

.admin-menu {
  border-right: none;
  background: transparent;
}

.admin-menu :deep(.el-menu-item) {
  color: rgba(255, 255, 255, 0.72);
}

.admin-menu :deep(.el-menu-item.is-active) {
  color: #fff;
  background: rgba(255, 255, 255, 0.1);
}

.admin-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.admin-header {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  background: #fff;
  border-bottom: 1px solid var(--tc-line, #e5e7eb);
}

.back-link {
  color: var(--tc-brand-dark, #2f6feb);
  font-size: 14px;
}

.admin-user {
  display: flex;
  align-items: center;
  gap: 12px;
}

.admin-user-name {
  font-size: 14px;
  color: var(--tc-ink-2, #4b5563);
}

.admin-content {
  flex: 1;
  padding: 24px;
  overflow: auto;
}
</style>
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功（页面组件仍为占位）。

---

### 任务 27：AdminMovieView

**文件：**
- 创建：`frontend/src/views/admin/AdminMovieView.vue`（覆盖占位）

- [ ] **步骤 1：写入完整组件**

```vue
<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createMovie,
  listAllMovies,
  updateMovie,
  updateMovieStatus,
} from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { formatDate } from '@/utils/format'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('movie:write'))

const loading = ref(false)
const movies = ref([])
const keyword = ref('')
const statusFilter = ref('')
const dialogVisible = ref(false)
const editingId = ref(null)
const submitting = ref(false)
const formRef = ref()

const form = reactive({
  title: '',
  director: '',
  actors: '',
  durationMin: 120,
  rating: 8.0,
  releaseDate: '',
  status: 1,
})

const rules = {
  title: [{ required: true, message: '请输入片名', trigger: 'blur' }],
  durationMin: [{ required: true, message: '请输入片长', trigger: 'blur' }],
  releaseDate: [{ required: true, message: '请选择上映日期', trigger: 'change' }],
}

const filtered = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  return movies.value.filter((movie) => {
    const hasStatusFilter =
      statusFilter.value !== '' && statusFilter.value != null
    if (hasStatusFilter && movie.status !== Number(statusFilter.value)) {
      return false
    }
    if (!key) return true
    return [movie.title, movie.director, movie.actors].some((field) =>
      String(field ?? '').toLowerCase().includes(key),
    )
  })
})

async function load() {
  loading.value = true
  try {
    movies.value = await listAllMovies()
  } finally {
    loading.value = false
  }
}

function resetForm() {
  form.title = ''
  form.director = ''
  form.actors = ''
  form.durationMin = 120
  form.rating = 8.0
  form.releaseDate = ''
  form.status = 1
}

function openCreate() {
  editingId.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(movie) {
  editingId.value = movie.id
  form.title = movie.title ?? ''
  form.director = movie.director ?? ''
  form.actors = movie.actors ?? ''
  form.durationMin = movie.durationMin ?? 120
  form.rating = Number(movie.rating ?? 8.0)
  form.releaseDate = movie.releaseDate ?? ''
  form.status = movie.status ?? 1
  dialogVisible.value = true
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await updateMovie(editingId.value, payload)
      ElMessage.success('影片已更新')
    } else {
      await createMovie(payload)
      ElMessage.success('影片已创建')
    }
    dialogVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function toggleStatus(movie) {
  const next = movie.status === 1 ? 0 : 1
  const action = next === 1 ? '上架' : '下架'
  try {
    await ElMessageBox.confirm(`确定${action}《${movie.title}》吗？`, '提示', {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  await updateMovieStatus(movie.id, next)
  ElMessage.success(`已${action}`)
  await load()
}

onMounted(load)
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>影片管理</h1>
      <div class="page-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索片名 / 导演 / 主演"
          clearable
          class="search"
        />
        <el-select v-model="statusFilter" placeholder="全部状态" clearable class="status-select">
          <el-option label="上架" value="1" />
          <el-option label="下架" value="0" />
        </el-select>
        <el-button v-if="canWrite" type="primary" @click="openCreate">新增影片</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="filtered" stripe>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="title" label="片名" min-width="140" />
      <el-table-column prop="director" label="导演" min-width="120" />
      <el-table-column prop="actors" label="主演" min-width="180" />
      <el-table-column prop="durationMin" label="片长" width="80">
        <template #default="{ row }">{{ row.durationMin }} 分钟</template>
      </el-table-column>
      <el-table-column prop="rating" label="评分" width="80" />
      <el-table-column label="上映日期" width="120">
        <template #default="{ row }">{{ formatDate(row.releaseDate) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">
            {{ row.status === 1 ? '上架' : '下架' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button link type="warning" @click="toggleStatus(row)">
            {{ row.status === 1 ? '下架' : '上架' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑影片' : '新增影片'"
      width="520px"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="80px">
        <el-form-item label="片名" prop="title">
          <el-input v-model="form.title" maxlength="128" />
        </el-form-item>
        <el-form-item label="导演">
          <el-input v-model="form.director" maxlength="64" />
        </el-form-item>
        <el-form-item label="主演">
          <el-input v-model="form.actors" maxlength="255" placeholder="多人用英文逗号分隔" />
        </el-form-item>
        <el-form-item label="片长" prop="durationMin">
          <el-input-number v-model="form.durationMin" :min="1" :max="600" />
          <span class="unit">分钟</span>
        </el-form-item>
        <el-form-item label="评分">
          <el-input-number v-model="form.rating" :min="0" :max="10" :step="0.1" :precision="1" />
        </el-form-item>
        <el-form-item label="上映日期" prop="releaseDate">
          <el-date-picker
            v-model="form.releaseDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
          />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">上架</el-radio>
            <el-radio :value="0">下架</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.admin-page {
  background: #fff;
  border-radius: 12px;
  padding: 20px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.page-head h1 {
  font-size: 20px;
  margin: 0;
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search {
  width: 220px;
}

.status-select {
  width: 130px;
}

.unit {
  margin-left: 8px;
  color: var(--tc-ink-3, #6b7280);
  font-size: 13px;
}
</style>
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 28：AdminScheduleView

**文件：**
- 创建：`frontend/src/views/admin/AdminScheduleView.vue`（覆盖占位）

- [ ] **步骤 1：写入完整组件**

```vue
<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import {
  createSchedule,
  listAdminSchedules,
  listAllMovies,
  listCinemas,
  updateSchedule,
  updateScheduleStatus,
} from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, formatMoney } from '@/utils/format'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('schedule:write'))

const loading = ref(false)
const schedules = ref([])
const movies = ref([])
const cinemas = ref([])

const filters = reactive({
  movieId: null,
  date: '',
  status: '',
})

const dialogVisible = ref(false)
const editingId = ref(null)
const submitting = ref(false)
const formRef = ref()

const form = reactive({
  movieId: null,
  cinemaId: null,
  hallName: '',
  startTime: '',
  endTime: '',
  price: 45,
  status: 1,
})

const rules = {
  movieId: [{ required: true, message: '请选择影片', trigger: 'change' }],
  cinemaId: [{ required: true, message: '请选择影院', trigger: 'change' }],
  hallName: [{ required: true, message: '请输入影厅', trigger: 'blur' }],
  startTime: [{ required: true, message: '请选择开始时间', trigger: 'change' }],
  endTime: [{ required: true, message: '请选择结束时间', trigger: 'change' }],
  price: [{ required: true, message: '请输入票价', trigger: 'blur' }],
}

const selectedMovie = computed(() =>
  movies.value.find((movie) => movie.id === form.movieId),
)

function autoFillEndTime() {
  // 编辑已有场次时不自动改结束时间，避免覆盖管理员原本设置的值
  if (editingId.value) return
  if (!form.startTime || !selectedMovie.value?.durationMin) return
  form.endTime = dayjs(form.startTime)
    .add(selectedMovie.value.durationMin, 'minute')
    .format('YYYY-MM-DDTHH:mm:ss')
}

watch(() => form.startTime, autoFillEndTime)
watch(() => form.movieId, autoFillEndTime)

async function loadOptions() {
  const [movieList, cinemaList] = await Promise.all([
    listAllMovies(),
    listCinemas(),
  ])
  movies.value = movieList
  cinemas.value = cinemaList
}

async function loadSchedules() {
  loading.value = true
  try {
    schedules.value = await listAdminSchedules({
      movieId: filters.movieId || undefined,
      date: filters.date || undefined,
      status:
        filters.status === '' || filters.status == null
          ? undefined
          : Number(filters.status),
    })
  } finally {
    loading.value = false
  }
}

watch(
  () => [filters.movieId, filters.date, filters.status],
  loadSchedules,
)

function resetForm() {
  form.movieId = null
  form.cinemaId = null
  form.hallName = ''
  form.startTime = ''
  form.endTime = ''
  form.price = 45
  form.status = 1
}

function openCreate() {
  editingId.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  form.movieId = row.movieId
  form.cinemaId = row.cinemaId
  form.hallName = row.hallName ?? ''
  form.startTime = row.startTime ?? ''
  form.endTime = row.endTime ?? ''
  form.price = Number(row.price ?? 0)
  form.status = row.status ?? 1
  dialogVisible.value = true
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await updateSchedule(editingId.value, payload)
      ElMessage.success('场次已更新')
    } else {
      await createSchedule(payload)
      ElMessage.success('场次已创建，座位已生成')
    }
    dialogVisible.value = false
    await loadSchedules()
  } finally {
    submitting.value = false
  }
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  const action = next === 1 ? '恢复' : '停售'
  try {
    await ElMessageBox.confirm(`确定${action}该场次吗？`, '提示', {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  await updateScheduleStatus(row.id, next)
  ElMessage.success(`已${action}`)
  await loadSchedules()
}

onMounted(async () => {
  await loadOptions()
  await loadSchedules()
})
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>排片管理</h1>
      <div class="page-actions">
        <el-select v-model="filters.movieId" placeholder="全部影片" clearable class="filter-select">
          <el-option
            v-for="movie in movies"
            :key="movie.id"
            :label="movie.title"
            :value="movie.id"
          />
        </el-select>
        <el-date-picker
          v-model="filters.date"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="选择日期"
          class="filter-date"
        />
        <el-select v-model="filters.status" placeholder="全部状态" clearable class="status-select">
          <el-option label="可售" value="1" />
          <el-option label="停售" value="0" />
        </el-select>
        <el-button v-if="canWrite" type="primary" @click="openCreate">新增场次</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="schedules" stripe>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="movieTitle" label="影片" min-width="140" />
      <el-table-column prop="cinemaName" label="影院" min-width="160" />
      <el-table-column prop="hallName" label="影厅" width="110" />
      <el-table-column label="开始时间" width="160">
        <template #default="{ row }">{{ formatDateTime(row.startTime) }}</template>
      </el-table-column>
      <el-table-column label="结束时间" width="160">
        <template #default="{ row }">{{ formatDateTime(row.endTime) }}</template>
      </el-table-column>
      <el-table-column label="票价" width="100">
        <template #default="{ row }">{{ formatMoney(row.price) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">
            {{ row.status === 1 ? '可售' : '停售' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button link type="warning" @click="toggleStatus(row)">
            {{ row.status === 1 ? '停售' : '恢复' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑场次' : '新增场次'"
      width="560px"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
        <el-form-item label="影片" prop="movieId">
          <el-select v-model="form.movieId" placeholder="选择影片" filterable>
            <el-option
              v-for="movie in movies"
              :key="movie.id"
              :label="`${movie.title}（${movie.durationMin} 分钟）`"
              :value="movie.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="影院" prop="cinemaId">
          <el-select v-model="form.cinemaId" placeholder="选择影院" filterable>
            <el-option
              v-for="cinema in cinemas"
              :key="cinema.id"
              :label="`${cinema.name}（${cinema.city}）`"
              :value="cinema.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="影厅" prop="hallName">
          <el-input v-model="form.hallName" maxlength="64" placeholder="例如 1 号厅" />
        </el-form-item>
        <el-form-item label="开始时间" prop="startTime">
          <el-date-picker
            v-model="form.startTime"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择开始时间"
          />
        </el-form-item>
        <el-form-item label="结束时间" prop="endTime">
          <el-date-picker
            v-model="form.endTime"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择结束时间"
          />
        </el-form-item>
        <el-form-item label="票价" prop="price">
          <el-input-number v-model="form.price" :min="0" :precision="2" :step="5" />
          <span class="unit">元</span>
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">可售</el-radio>
            <el-radio :value="0">停售</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.admin-page {
  background: #fff;
  border-radius: 12px;
  padding: 20px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.page-head h1 {
  font-size: 20px;
  margin: 0;
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-select {
  width: 200px;
}

.filter-date {
  width: 160px;
}

.status-select {
  width: 130px;
}

.unit {
  margin-left: 8px;
  color: var(--tc-ink-3, #6b7280);
  font-size: 13px;
}
</style>
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 29：AdminUserRoleView

**文件：**
- 创建：`frontend/src/views/admin/AdminUserRoleView.vue`（覆盖占位）

- [ ] **步骤 1：写入完整组件**

```vue
<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { assignUserRoles, listAdminUsers, listRoles } from '@/api/admin'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('rbac:write'))

const loading = ref(false)
const saving = ref(false)
const users = ref([])
const roles = ref([])
const keyword = ref('')

const dialogVisible = ref(false)
const currentUser = ref(null)
const selectedRoleCodes = ref([])

async function loadRoles() {
  roles.value = await listRoles()
}

async function loadUsers() {
  loading.value = true
  try {
    users.value = await listAdminUsers(keyword.value.trim())
  } finally {
    loading.value = false
  }
}

function openAssign(user) {
  currentUser.value = user
  selectedRoleCodes.value = user.roles.map((role) => role.code)
  dialogVisible.value = true
}

async function save() {
  if (!currentUser.value) return
  saving.value = true
  try {
    await assignUserRoles(currentUser.value.userId, selectedRoleCodes.value)
    ElMessage.success('角色已更新，该用户需要重新登录后生效')
    dialogVisible.value = false
    await loadUsers()
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadRoles(), loadUsers()])
})
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>用户角色</h1>
      <div class="page-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索用户名 / 昵称"
          clearable
          class="search"
          @keyup.enter="loadUsers"
          @clear="loadUsers"
        />
        <el-button @click="loadUsers">查询</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="users" stripe>
      <el-table-column prop="userId" label="ID" width="80" />
      <el-table-column prop="username" label="用户名" min-width="140" />
      <el-table-column prop="nickname" label="昵称" min-width="120" />
      <el-table-column prop="phone" label="手机号" min-width="140" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'danger'">
            {{ row.status === 1 ? '正常' : '禁用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="角色" min-width="220">
        <template #default="{ row }">
          <el-tag
            v-for="role in row.roles"
            :key="role.code"
            class="role-tag"
            type="info"
          >
            {{ role.name }}
          </el-tag>
          <span v-if="!row.roles.length" class="muted">未分配</span>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openAssign(row)">分配角色</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="dialogVisible" title="分配角色" width="520px">
      <div v-if="currentUser" class="assign-user">
        用户：{{ currentUser.username }}（{{ currentUser.nickname || '未设置昵称' }}）
      </div>
      <el-checkbox-group v-model="selectedRoleCodes" class="role-list">
        <el-checkbox
          v-for="role in roles"
          :key="role.code"
          :value="role.code"
          class="role-item"
        >
          <div class="role-name">{{ role.name }}（{{ role.code }}）</div>
          <div class="role-desc">{{ role.description }}</div>
          <div class="role-perms">
            权限：{{ role.permissions.length ? role.permissions.join('、') : '无' }}
          </div>
        </el-checkbox>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.admin-page {
  background: #fff;
  border-radius: 12px;
  padding: 20px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.page-head h1 {
  font-size: 20px;
  margin: 0;
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.search {
  width: 220px;
}

.role-tag {
  margin-right: 6px;
  margin-bottom: 4px;
}

.muted {
  color: var(--tc-ink-3, #6b7280);
  font-size: 13px;
}

.assign-user {
  margin-bottom: 16px;
  color: var(--tc-ink-2, #4b5563);
}

.role-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.role-item {
  height: auto;
  align-items: flex-start;
  padding: 10px;
  border: 1px solid var(--tc-line, #e5e7eb);
  border-radius: 8px;
}

.role-name {
  font-weight: 600;
  color: var(--tc-ink, #111827);
}

.role-desc,
.role-perms {
  font-size: 12px;
  color: var(--tc-ink-3, #6b7280);
  line-height: 1.6;
}
</style>
```

- [ ] **步骤 2：构建验证**

```bash
cd frontend && npm run build
```

预期：构建成功。

---

### 任务 30：文档与最终验证

**文件：**
- 修改：`README.md`
- 修改：`frontend/README.md`

- [ ] **步骤 1：README 增加后台入口、账号与迁移说明**

在「启动购票前端」之后加入：

```markdown
### 后台管理

- 入口：`http://127.0.0.1:5173/admin`
- 种子账号：`alice / 123456`（超级管理员）
- 普通用户：`bob / 123456`（无后台权限）
- 角色：`SUPER_ADMIN`、`MOVIE_ADMIN`、`SCHEDULE_ADMIN`、`USER`
- 权限调整后需要重新登录，JWT 中的权限不会自动刷新。
- 已有数据卷必须先执行 `docker/init-sql/09-rbac.sql`：

```bash
docker exec tc-mysql mysql -uroot -p"$(grep '^MYSQL_ROOT_PASSWORD=' docker/.env | cut -d= -f2)" \
  < docker/init-sql/09-rbac.sql
```
```

- [ ] **步骤 2：后端完整编译与测试**

```bash
mvn -q -pl ticket-user-service,ticket-movie-service,ticket-seat-service,ticket-gateway -am test
```

预期：BUILD SUCCESS。

- [ ] **步骤 3：前端最终构建**

```bash
cd frontend
npm run build
```

预期：构建成功，`dist/` 生成。

- [ ] **步骤 4：确认无 TS 残留**

```bash
cd frontend
grep -rn 'lang="ts"' src --include="*.vue" || true
find src -name "*.ts" -o -name "*.d.ts"
grep -rn "import type" src || true
```

预期：无输出。

- [ ] **步骤 5：手工验证清单**

1. 执行 `09-rbac.sql` 后，`alice / 123456` 登录 → Header 出现「后台管理」。
2. `/admin/movies` 新增影片 → 前台首页可见。
3. `/admin/schedules` 新建场次 → 前台该影片详情出现场次，选座页显示 6×8 座位。
4. `bob / 123456` 登录 → 无后台入口；直接访问 `/admin/movies` 被挡回首页。
5. alice 把 bob 设为 `MOVIE_ADMIN` → bob 重新登录后只看到「影片管理」。
6. 用 bob 的 token 直接请求 `/api/admin/schedule/list` → 403。
7. 尝试把最后一个 `SUPER_ADMIN` 移除 → 400「系统至少需要保留一个超级管理员」。

---

## 自检记录

- **规格覆盖度：** RBAC 数据模型、权限映射、登录 JWT、网关校验、user-service 管理接口、movie-service 管理接口、seat-service 内部接口、SQL 脚本、前端认证状态、路由守卫、三个管理页面、TS→JS 全量迁移、删除清单、README 均有对应任务。
- **占位符扫描：** 无 TODO / 待定；每个新文件均给出完整代码；转换任务给出逐文件类型删除位置与示例。
- **类型一致性：** 后端 DTO 字段、权限字符串、前端 API 路径、路由 path 与 spec 一致；`RbacService` 依赖的 DTO 在任务 6 创建，任务 4 步骤 4 已注明顺序。
- **已知顺序依赖：** 任务 18 的 router 引用任务 26~29 的组件，任务 19 步骤 2 要求先创建占位组件；任务 23 的删除操作已获用户确认。
- **已修正的实现陷阱：** mock insert 回填主键、`isSafeRedirect` 处理数组 query、编辑场次不覆盖结束时间、网关精确路径规则。
