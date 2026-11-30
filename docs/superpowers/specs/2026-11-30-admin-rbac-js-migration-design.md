# 后台管理 + 多角色 RBAC + 前端 TS→JS 迁移 设计规格

- 日期：2026-11-30
- 分支：feat/ticketing
- 状态：已批准，待编写实现计划

## 1. 背景与目标

当前项目只有购票前台，没有后台管理能力；前端全部使用 TypeScript，使用者不熟悉 TS。

本次目标：

1. 新增后台管理页面，覆盖影片管理、排片管理、用户角色分配。
2. 实现多角色 RBAC：用户与角色多对多，角色到权限的映射固定在代码中。
3. 把前端从 TypeScript 全量迁移到 JavaScript，不再保留 TS 工具链。
4. 新建场次时自动生成座位，保证后台创建的场次可以立即选座。

## 2. 范围

### 做

- 后台独立布局与三个管理页面：影片管理、排片管理、用户角色。
- 管理端接口 `/api/admin/**` 与网关权限校验。
- `role`、`user_role` 两张表及种子数据、迁移脚本。
- 影片/影院/场次的增改与状态切换。
- 新建场次自动生成 `6 × 8 = 48` 个座位。
- 前端 29 个 Vue 文件、25 个 TS 文件迁移为 JS。
- 删除 TS 专用配置与类型文件（已获用户确认）。

### 不做

- 订单管理、退款审核、用户禁用。
- 图片上传、富文本、分页（数据量小，先全量查询 + 前端筛选）。
- 数据库动态权限：不允许在后台新建权限点或修改角色→权限映射。
- 角色变更后旧 JWT 的自动刷新（要求重新登录）。
- 不做 git commit / push。

## 3. 总体架构

```
浏览器
  │  JWT（含 perms）
  ▼
ticket-gateway
  │  1. /api/admin/** 按「方法 + 路径」校验 perms
  │  2. 通过后注入 X-User-Id
  ├──────────────► ticket-user-service   /api/admin/user/**、/api/admin/role/**
  ├──────────────► ticket-movie-service  /api/admin/movie/**、/api/admin/schedule/**、/api/admin/cinema/**
  │                        │
  │                        └── Feign ──► ticket-seat-service  /internal/seat/init
  └──────────────► 其他 /api/** 保持原状
```

- 权限判断只在网关做一次；下游服务信任 `X-User-Id`。
- 内部接口 `/internal/**` 不在网关路由表内，外网不可达。

## 4. 后端设计

### 4.1 RBAC 数据模型（ticket_user 库）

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

- 不建外键，保持与现有表一致。
- `role.code` 是代码与数据库之间的稳定标识。
- `user` 表不新增 `role` 列。

### 4.2 权限点与角色映射

权限点（字符串常量）：

| 权限点 | 含义 |
|---|---|
| `movie:read` | 查看影片、影院列表 |
| `movie:write` | 新增/编辑/上架下架影片 |
| `schedule:read` | 查看场次 |
| `schedule:write` | 新增/编辑/停售场次 |
| `rbac:read` | 查看角色、用户角色 |
| `rbac:write` | 分配用户角色 |

角色映射：

| 角色 code | 名称 | 权限 |
|---|---|---|
| `SUPER_ADMIN` | 超级管理员 | 全部 6 个权限 |
| `MOVIE_ADMIN` | 影片管理员 | `movie:read`、`movie:write` |
| `SCHEDULE_ADMIN` | 排片管理员 | `movie:read`、`schedule:read`、`schedule:write` |
| `USER` | 普通用户 | 无 |

实现位置：`ticket-user-service` 的 `Permissions`、`RolePermissions` 两个类。映射只在这一处维护。

### 4.3 登录与 JWT

- 注册：创建用户后自动分配 `USER` 角色。若 `role` 表尚未初始化（未执行 `09-rbac.sql` 的旧库），查不到 `USER` 角色时跳过分配并记录警告，不让注册失败。
- 登录：
  1. 校验用户名密码与账号状态。
  2. 查询该用户全部角色。
  3. 展开为权限并集。
  4. `JwtUtil.generate(userId, username, perms)` 写入 JWT 的 `perms` 声明。
- `LoginResponse` 新增：

```json
{
  "token": "...",
  "userId": 1,
  "username": "alice",
  "nickname": "爱丽丝",
  "roles": ["SUPER_ADMIN"],
  "permissions": ["movie:read", "movie:write", "schedule:read", "schedule:write", "rbac:read", "rbac:write"]
}
```

- 角色变更后，旧 token 中的 `perms` 不变，必须重新登录才生效。写入 README。

### 4.4 网关（ticket-gateway）

路由：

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

`JwtAuthFilter` 流程：

1. 公开前缀直接放行（保持现状）。
2. 无 token / 解析失败 → 401。
3. 路径以 `/api/admin/` 开头时，按「方法 + 路径」查所需权限；JWT `perms` 不含则 403。
4. 通过后注入 `X-User-Id`。

权限映射表：

| 方法 | 路径 | 权限 |
|---|---|---|
| GET | `/api/admin/movie/**`、`/api/admin/cinema/**` | `movie:read` |
| POST/PUT/PATCH/DELETE | `/api/admin/movie/**` | `movie:write` |
| GET | `/api/admin/schedule/**` | `schedule:read` |
| POST/PUT/PATCH/DELETE | `/api/admin/schedule/**` | `schedule:write` |
| GET | `/api/admin/user/**`、`/api/admin/role/**` | `rbac:read` |
| PUT | `/api/admin/user/*/roles` | `rbac:write` |
| 其他 | `/api/admin/**` | 默认拒绝（403） |

- 映射实现在 `AdminPermissionRules`，使用 `AntPathMatcher`。规则按「具体到宽泛」排序：`PUT /api/admin/user/*/roles`（`rbac:write`）必须排在 `GET/PUT /api/admin/user/**`（`rbac:read`）之前。
- `UnauthorizedWriter` 增加通用写出方法 `write(response, HttpStatus, code, message)`，保留原 401 方法。
- 403 响应体：`{"code":403,"message":"没有权限","data":null,"success":false}`。

### 4.5 user-service 管理接口

新增 `AdminRbacController`，前缀 `/api/admin`：

| 方法 | 路径 | 权限 | 请求/响应 |
|---|---|---|---|
| GET | `/admin/role/list` | `rbac:read` | `[{ code, name, description, permissions }]` |
| GET | `/admin/user/list?keyword=` | `rbac:read` | `[{ userId, username, nickname, phone, status, roles: [{ code, name }] }]` |
| PUT | `/admin/user/{id}/roles` | `rbac:write` | body `{ roleCodes: string[] }`，返回 `void` |

实现要点：

- `RbacService.permsOf(userId)`：查询用户角色 → 角色编码集合 → 权限并集。
- `RbacService.assignRoles(userId, roleCodes)`：
  - 校验用户存在。
  - 校验每个 `roleCode` 在 `role` 表中存在。
  - **保护**：若目标用户当前拥有 `SUPER_ADMIN`、本次提交的角色集合不含 `SUPER_ADMIN`，且系统中没有其他 `SUPER_ADMIN`，则拒绝，抛 `BusinessException(BAD_REQUEST, "系统至少需要保留一个超级管理员")`。
  - 删除原 `user_role`，批量插入新关联，整个过程 `@Transactional`。
- 用户列表不返回 `password` 字段。
- 关键字匹配用户名或昵称，`keyword` 为空时返回全部。

新增类：

- `entity/Role.java`、`entity/UserRole.java`
- `mapper/RoleMapper.java`、`mapper/UserRoleMapper.java`
- `service/RbacService.java`
- `controller/AdminRbacController.java`
- `dto/AdminUserResponse.java`、`dto/AdminRoleView.java`、`dto/AssignRolesRequest.java`
- `security/Permissions.java`、`security/RolePermissions.java`

### 4.6 movie-service 管理接口

新增 `controller/admin` 包，统一前缀 `/api/admin`：

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/admin/movie/list` | `movie:read` | 全部影片（含下架），按 id 排序 |
| POST | `/admin/movie` | `movie:write` | 新增影片 |
| PUT | `/admin/movie/{id}` | `movie:write` | 编辑影片 |
| PATCH | `/admin/movie/{id}/status?status=0\|1` | `movie:write` | 上架/下架 |
| GET | `/admin/cinema/list` | `movie:read` | 影院下拉数据 |
| GET | `/admin/schedule/list?movieId=&date=&status=` | `schedule:read` | 场次列表，带影片名、影院名 |
| POST | `/admin/schedule` | `schedule:write` | 新建场次并生成座位 |
| PUT | `/admin/schedule/{id}` | `schedule:write` | 编辑场次 |
| PATCH | `/admin/schedule/{id}/status?status=0\|1` | `schedule:write` | 停售/恢复 |

DTO 与校验：

- `MovieUpsertRequest`
  - `title`：`@NotBlank`、`@Size(max=128)`
  - `director`：`@Size(max=64)`
  - `actors`：`@Size(max=255)`
  - `durationMin`：`@NotNull`、`@Min(1)`
  - `rating`：`@DecimalMin("0.0")`、`@DecimalMax("10.0")`
  - `releaseDate`：`@NotNull`
  - `status`：`@Min(0)`、`@Max(1)`
- `ScheduleUpsertRequest`
  - `movieId`、`cinemaId`：`@NotNull`
  - `hallName`：`@NotBlank`、`@Size(max=64)`
  - `startTime`、`endTime`：`@NotNull`
  - `price`：`@NotNull`、`@DecimalMin("0.00")`
  - `status`：`@Min(0)`、`@Max(1)`
  - 服务层校验 `endTime > startTime`，否则 400「结束时间必须晚于开始时间」。
  - 校验 `movieId`、`cinemaId` 存在，否则 404。
- `AdminScheduleView`
  - `id, movieId, movieTitle, cinemaId, cinemaName, hallName, startTime, endTime, price, status`

新建场次流程：

1. `@Transactional` 开始。
2. 插入 `schedule`。
3. 通过 Feign 调用 seat-service `POST /internal/seat/init`，body `{ scheduleId, rows: 6, cols: 8 }`。
4. 返回数量正常则提交；任一步失败抛 `BusinessException`，本地事务回滚。
5. 座位初始化接口幂等，重试不会产生重复座位。

依赖变更（movie-service）：

- `spring-cloud-starter-openfeign`
- `spring-cloud-starter-loadbalancer`（必须显式声明，openfeign 里的 loadbalancer 是 optional）
- 启动类加 `@EnableFeignClients(basePackages = "com.ticketcloud.movie.client")`
- 新增 `client/SeatInitClient.java`

### 4.7 seat-service 内部接口

- 新增 `InternalSeatController`，前缀 `/internal/seat`。
- `POST /internal/seat/init`，body `{ scheduleId, rows, cols }`。
- 逻辑：
  - 校验 `scheduleId`、`rows`、`cols` 为正数；`rows × cols` 限制上限（例如 1000），防止误用。
  - 若该 `scheduleId` 已有座位，直接返回已有数量（幂等）。
  - 否则循环插入 `rows × cols` 个座位：`seatType = 0`、`status = 0`。
  - `@Transactional`。
- 路径不在 `/api/**` 下，网关不转发。

### 4.8 数据库脚本

- `docker/init-sql/02-ticket-user.sql`：新增 `role`、`user_role` 建表语句。
- `docker/init-sql/07-seed-data.sql`：
  - 插入 4 个角色。
  - `alice` 分配 `SUPER_ADMIN`。
  - `bob` 分配 `USER`。
- 新增 `docker/init-sql/09-rbac.sql`（已有数据卷手工执行）：
  - `CREATE TABLE IF NOT EXISTS role / user_role`
  - `INSERT IGNORE` 4 个角色
  - 给 `alice`、`bob` 分配角色（`INSERT IGNORE`）
  - 可重复执行。
- README 增加说明：已有数据库必须先执行 `09-rbac.sql`。

### 4.9 错误处理

- 校验失败：400，消息直接给用户看。
- 未登录/ token 失效：401。
- 登录但权限不足：403「没有权限」。
- 资源不存在：404。
- 座位初始化失败：抛业务异常，场次事务回滚，前端提示「场次创建失败，座位初始化异常」。
- 最后一个 `SUPER_ADMIN` 被移除：400「系统至少需要保留一个超级管理员」。

## 5. 前端设计

### 5.1 TS → JS 全量迁移

范围：

- 29 个 `.vue`：去掉 `lang="ts"`，删除脚本内类型语法。
- 25 个 TS 文件重命名为 `.js`：
  - `src/api/` 8 个
  - `src/composables/` 6 个
  - `src/utils/` 6 个
  - `src/stores/` 2 个
  - `src/router/index.ts` 1 个
  - `src/main.ts` 1 个
  - `vite.config.ts` 1 个
- 删除：
  - `frontend/tsconfig.json`
  - `frontend/src/env.d.ts`
  - `frontend/src/types/api.ts`
  - `frontend/src/types/view.ts`
- `package.json`：
  - `build` 改为 `vite build`
  - 删除 `typecheck` 脚本
  - 移除 `typescript`、`vue-tsc`、`@types/node`、`@types/qrcode`
- `index.html` 入口改为 `/src/main.js`。

迁移规则：

- 移除类型注解、泛型、`interface`、`type`、`import type`、`as` 断言、非空断言。
- 行为逻辑不变。
- `http.get<T>()` 改为 `http.get()`。
- `ref<T>()` 改为 `ref()`。
- 不保留 JSDoc typedef。
- 每批修改后用 `npm run build` 验证。

### 5.2 认证与权限状态

`src/stores/auth.js`：

- 登录响应新增 `roles`、`permissions`。
- `user` 持久化对象扩展为 `{ userId, username, nickname, roles, permissions }`。
- 新增：
  - `can(permission)`：`permissions` 是否包含指定权限。
  - `hasAdminAccess`：`permissions.length > 0`。
- 兼容旧 localStorage：字段缺失时按空数组处理，不报错。

### 5.3 路由与守卫

新增路由：

| 路径 | 组件 | meta |
|---|---|---|
| `/admin` | `AdminLayout.vue` | `requiresAuth`、`requiresAdmin` |
| `/admin/movies` | `AdminMovieView.vue` | `perm: 'movie:read'` |
| `/admin/schedules` | `AdminScheduleView.vue` | `perm: 'schedule:read'` |
| `/admin/users` | `AdminUserRoleView.vue` | `perm: 'rbac:read'` |

守卫逻辑：

1. 未登录 → 登录页（沿用现有逻辑）。
2. 访问 `/admin` → 跳转当前用户第一个有权限的菜单；一个都没有 → 提示「没有管理员权限」并回首页。
3. 访问具体管理页且缺少 `meta.perm` → 提示「没有权限」并回首页。
4. 普通前台路由逻辑不变。

Header 入口：

- 桌面下拉与移动端抽屉中，`auth.hasAdminAccess` 为真时显示「后台管理」。
- 点击跳转 `/admin`，由守卫决定落到哪个页面。

### 5.4 管理页面

`AdminLayout.vue`：

- 左侧菜单按权限过滤：影片管理 / 排片管理 / 用户角色。
- 顶部：后台标题、返回前台、当前用户名、退出登录。
- 使用 Element Plus `el-menu`、`el-container`，沿用现有设计 token。

`AdminMovieView.vue`：

- 工具栏：关键字搜索、状态筛选、新增影片。
- 表格列：ID、片名、导演、主演、片长、评分、上映日期、状态、操作。
- 操作：编辑、上架/下架（二次确认）。
- 新增/编辑共用 `el-dialog` + `el-form`，校验规则与后端一致。
- 无 `movie:write` 时隐藏新增/编辑/上下架按钮。

`AdminScheduleView.vue`：

- 筛选：影片下拉、日期、状态。
- 表格列：ID、影片、影院、影厅、开始时间、结束时间、票价、状态、操作。
- 操作：编辑、停售/恢复。
- 新增/编辑弹窗：
  - 影片、影院、影厅、开始时间、结束时间、票价、状态。
  - 选择影片与开始时间后，按片长自动计算结束时间（可手动改）。
- 新建成功提示「场次已创建，座位已生成」。
- 无 `schedule:write` 时隐藏写操作按钮。

`AdminUserRoleView.vue`：

- 工具栏：关键字搜索。
- 表格列：用户 ID、用户名、昵称、手机号、状态、角色标签、操作。
- 操作：分配角色（弹窗，`el-checkbox-group` 多选）。
- 保存后提示「角色已更新，该用户需要重新登录后生效」。
- 无 `rbac:write` 时隐藏分配按钮。

### 5.5 前端 API 模块

新增 `src/api/admin.js`：

- 影片：`listAllMovies`、`createMovie`、`updateMovie`、`updateMovieStatus`
- 影院：`listCinemas`
- 场次：`listAdminSchedules`、`createSchedule`、`updateSchedule`、`updateScheduleStatus`
- RBAC：`listRoles`、`listAdminUsers`、`assignUserRoles`

全部通过现有 `request` 拦截器，自动携带 token、统一错误提示。

## 6. 关键流程

### 6.1 管理员登录

1. 前端提交用户名密码。
2. user-service 校验并查询角色 → 权限并集 → 签发带 `perms` 的 JWT。
3. 返回 token、roles、permissions。
4. 前端保存到 Pinia + localStorage。
5. Header 显示「后台管理」。

### 6.2 新建场次

1. 管理员在排片页填写表单。
2. 前端调用 `POST /api/admin/schedule`。
3. 网关校验 `schedule:write`。
4. movie-service 插入场次，Feign 调 seat-service 生成 48 个座位。
5. 成功返回；失败回滚场次并返回错误。
6. 前台选座页可立即看到座位图。

### 6.3 分配角色

1. 超级管理员在用户角色页选择用户与角色。
2. 前端调用 `PUT /api/admin/user/{id}/roles`。
3. 网关校验 `rbac:write`。
4. user-service 校验角色存在 + 至少保留一个超级管理员，事务内替换关联。
5. 被修改用户重新登录后获得新权限。

## 7. 测试与验证

### 自动验证

- 后端编译：
  `mvn -q -pl ticket-user-service,ticket-movie-service,ticket-seat-service,ticket-gateway -am -DskipTests compile`
- 新增 `RolePermissionsTest`：验证 4 个角色展开后的权限集合。
- 前端构建：
  `cd frontend && npm run build`
- 全局搜索确认无 TS 残留：
  - 无 `lang="ts"`
  - 无 `.ts` 源文件
  - 无 `import type`

### 手工验证

1. `alice / 123456` 登录 → 看到「后台管理」。
2. 新增影片 → 前台列表可见。
3. 新建场次 → 前台选座页显示 6×8 座位。
4. `bob / 123456` 登录 → 无后台入口，直接访问 `/admin/movies` 被挡回首页。
5. `alice` 把 `bob` 设为 `MOVIE_ADMIN`；`bob` 重新登录 → 只看到影片管理。
6. 用 `bob` 的 token 直接请求 `/api/admin/schedule/list` → 403。
7. 尝试移除最后一个 `SUPER_ADMIN` → 400。
8. 已有数据库先执行 `09-rbac.sql`，验证登录与后台可用。

## 8. 风险与注意事项

- **已有数据卷迁移**：`init-sql` 只在首次初始化时执行，老环境必须手工跑 `09-rbac.sql`。
- **权限缓存**：JWT 里的 `perms` 在登录时固化，角色调整后需要重新登录。
- **网关默认拒绝**：新增 `/api/admin/**` 接口若忘记登记权限映射，会被 403，属于预期行为。
- **跨服务座位初始化**：Feign 调用在本地事务内，失败会回滚场次；座位接口幂等，重试安全。
- **删除文件**：4 个 TS 专用文件已获用户确认删除；不执行任何 git commit / push。
- **后台写操作**：前端按权限显隐只是体验优化，最终以网关校验为准。

## 9. 文件变更清单

### 新增（后端）

- `ticket-user-service/.../entity/Role.java`
- `ticket-user-service/.../entity/UserRole.java`
- `ticket-user-service/.../mapper/RoleMapper.java`
- `ticket-user-service/.../mapper/UserRoleMapper.java`
- `ticket-user-service/.../service/RbacService.java`
- `ticket-user-service/.../controller/AdminRbacController.java`
- `ticket-user-service/.../dto/AdminUserResponse.java`
- `ticket-user-service/.../dto/AdminRoleView.java`
- `ticket-user-service/.../dto/AssignRolesRequest.java`
- `ticket-user-service/.../security/Permissions.java`
- `ticket-user-service/.../security/RolePermissions.java`
- `ticket-user-service/src/test/java/.../security/RolePermissionsTest.java`
- `ticket-movie-service/.../controller/admin/AdminMovieController.java`
- `ticket-movie-service/.../controller/admin/AdminScheduleController.java`
- `ticket-movie-service/.../controller/admin/AdminCinemaController.java`
- `ticket-movie-service/.../dto/MovieUpsertRequest.java`
- `ticket-movie-service/.../dto/ScheduleUpsertRequest.java`
- `ticket-movie-service/.../dto/AdminScheduleView.java`
- `ticket-movie-service/.../client/SeatInitClient.java`
- `ticket-seat-service/.../controller/InternalSeatController.java`
- `ticket-seat-service/.../service/SeatInitService.java`
- `ticket-gateway/.../support/AdminPermissionRules.java`
- `docker/init-sql/09-rbac.sql`

### 修改（后端）

- `ticket-user-service/.../service/AuthService.java`
- `ticket-user-service/.../dto/LoginResponse.java`
- `ticket-movie-service/pom.xml`
- `ticket-movie-service/.../MovieServiceApplication.java`
- `ticket-movie-service/.../service/MovieService.java`
- `ticket-movie-service/.../service/ScheduleService.java`
- `ticket-gateway/.../filter/JwtAuthFilter.java`
- `ticket-gateway/.../support/UnauthorizedWriter.java`
- `ticket-gateway/src/main/resources/application.yml`
- `docker/init-sql/02-ticket-user.sql`
- `docker/init-sql/07-seed-data.sql`
- `README.md`

### 新增（前端）

- `frontend/src/layouts/AdminLayout.vue`
- `frontend/src/views/admin/AdminMovieView.vue`
- `frontend/src/views/admin/AdminScheduleView.vue`
- `frontend/src/views/admin/AdminUserRoleView.vue`
- `frontend/src/api/admin.js`

### 修改 / 重命名（前端）

- 29 个 `.vue` 去掉 TypeScript。
- 25 个 `.ts` 改为 `.js`。
- `frontend/index.html`
- `frontend/package.json`
- `frontend/src/router/index.js`（新增后台路由与守卫）
- `frontend/src/stores/auth.js`（角色与权限状态）
- `frontend/src/components/common/AppHeader.vue`（后台入口）

### 删除（前端，已确认）

- `frontend/tsconfig.json`
- `frontend/src/env.d.ts`
- `frontend/src/types/api.ts`
- `frontend/src/types/view.ts`
