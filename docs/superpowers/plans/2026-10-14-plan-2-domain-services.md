# ticket_cloud 计划 2：基础域服务（user / movie / seat） 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 建成 user / movie / seat 三个可独立启动、可被 curl 调通的微服务，覆盖注册登录、场次查询、选座锁座三条能力。

**架构：** 每个服务是独立的 Spring Boot 应用，各自连自己的 schema，注册到 Nacos。服务内部路径带完整 `/api/<domain>` 前缀（网关不 StripPrefix，因此单独调试与经网关访问的路径完全一致）。选座用 Redisson `RBucket.trySet` 做无锁原子占位，占位成功才写库，写库失败则回滚占位。

**技术栈：** Spring Boot 3.5.16 / Spring Cloud Alibaba 2025.0.0.0 / MyBatis-Plus 3.5.17 / Redisson 3.52.0 / jjwt 0.13.0 / MySQL 8.4 / JDK 17

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

**前置：** 计划 1 已完成（父 POM、`ticket-common`、7 个中间件在 Docker 里跑、5 个库 + 种子数据就绪）

---

## 为什么把 7 个服务切成两个计划

原设计把 7 个服务放在一个计划里。实测下来那会是一份 4000+ 行的文档——写的时候上下文撑不住，执行的时候审查者也无法有效把关。按「每个计划产出一个能独立验证的软件」的原则切开：

| 计划 | 服务 | 产出 |
|---|---|---|
| **2（本计划）** | user / movie / seat | 能注册登录、能查影片场次、能锁座（用 curl 直接打服务端口验证） |
| 3 | order / payment / notification / gateway | 能走完下单→支付→出票全过程，且只能从网关进 |
| 4 | — | Seata 全局事务、Sentinel 四层规则、链路追踪、Kafka 生产语义 |
| 5 | — | ELK + Prometheus + Grafana + AlertManager |
| 6 | — | 演练手册 14 章 + 全部脚本 |

计划 2 结束时**还没有网关**，三个服务各自暴露 8081/8082/8083，直接 curl 访问。这不影响验证——反而让问题定位更简单（出错时不用怀疑是不是网关配错了）。

---

## 计划 1 留下的可复用资产

| 资产 | 位置 | 本计划怎么用 |
|---|---|---|
| `Result<T>` / `ResultCode` | `ticket-common` | 所有 Controller 的返回类型 |
| `BusinessException` / `GlobalExceptionHandler` | `ticket-common` | 业务异常，全局兜底已装配 |
| `UserContext.requireUserId(request)` | `ticket-common` | 从 `X-User-Id` 取身份 |
| `logback-spring.xml`（JSON + traceId） | `ticket-common` | 自动生效，无需每个服务再配 |
| 5 个 schema + 种子数据 | Docker MySQL | 直接连，不重建 |
| `docker/.env` 里的口令 | — | `root/root`（管理）、`ticket/ticket123`（应用） |

**`ticket-common` 的依赖是 `optional` 的**——所以每个服务必须自己声明 `spring-boot-starter-web`、`spring-boot-starter-validation`，否则编译不过。

## 已核实的 API 签名（直接照抄，不要凭印象改）

```java
// jjwt 0.13.0 —— 与 0.12.x 的构造器 API 一致（已 javap 核实）
Jwts.builder()
    .subject("1")
    .claim("username", "alice")
    .claim("perms", List.of("order:create"))
    .issuedAt(new Date())
    .expiration(new Date(System.currentTimeMillis() + expireMillis))
    .signWith(secretKey)          // io.jsonwebtoken.security.Keys.hmacShaKeyFor(bytes)
    .compact();

Jwts.parser().verifyWith(secretKey).build()
    .parseSignedClaims(token)     // 返回 Jws<Claims>
    .getPayload();

// Redisson 3.52.0 RBucket（已 javap 核实）
boolean trySet(V value, long ttl, TimeUnit unit);  // 对应 SET key value NX PX ttl，原子
V get();
V getAndDelete();
boolean delete();                                   // 来自 RObject
boolean expire(long ttl, TimeUnit unit);
```

## 跨服务约定

定了就不再改，后面的服务照抄。

**包结构**：`com.ticketcloud.<domain>`，子包 `entity` / `mapper` / `service` / `controller` / `dto` / `config`

**端口与数据库**：

| 服务 | 端口 | schema | 应用账号 |
|---|---|---|---|
| `ticket-user-service` | 8081 | `ticket_user` | `ticket/ticket123` |
| `ticket-movie-service` | 8082 | `ticket_movie` | 同上 |
| `ticket-seat-service` | 8083 | `ticket_seat` | 同上 |

**路径**：服务内部带完整前缀，网关不做 StripPrefix。

```
user-service    /api/user/register          公开
                /api/user/login             公开
                /api/user/profile           需身份
                /api/account/**             内部接口，供 order-service 调
movie-service   /api/movie/list             公开
                /api/movie/{id}             公开
                /api/schedule/list          公开
                /api/schedule/{id}          公开（计划 4 的热点参数限流落点）
seat-service    /api/seat/map/{scheduleId}  公开
                /api/seat/lock              内部接口
                /api/seat/release           内部接口
```

**身份传递**：由网关解析 JWT 后写入 `X-User-Id` 请求头。计划 2 里没有网关，所以 curl 时要**手工带这个头**来模拟。服务内部一律用 `UserContext.requireUserId(request)` 取，**不解析 token**。

**Nacos 注册必须显式指定 IP**：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1        # ← 每个服务都要写，漏了会出事
```

本机有 **7 个 IPv4 网卡**（VMware VMnet1 `192.168.111.1`、VMnet8 `192.168.168.1`、两个 WSL vEthernet、SV-Connection、真实以太网 `192.168.31.x`、Loopback）。Nacos 的自动网卡选择会挑中 **VMnet8 的 `192.168.168.1`**（已实测）。

后果：计划 3 里网关通过 Feign + LoadBalancer 调用服务时，会按 Nacos 里注册的 `192.168.168.1:8081` 去连。那个地址属于 VMware 虚拟网卡——禁用虚拟网卡就断，而且排查时看到一个莫名奇妙的 IP，很难联想到是「Nacos 选错网卡」而不是「网络不通」。

本项目所有服务都在同一台机器上，`127.0.0.1` 是唯一确定的答案。**每个服务的 application.yml 都不能漏这一行。**

**实体与表**：`@TableName` 直接对应表名；`order`、`user` 是 MySQL 保留字，必须用反引号转义（`@TableName("`order`")`）。

---

## 文件结构

```
ticket_cloud/
├── ticket-user-service/
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/ticketcloud/user/
│       │   ├── UserServiceApplication.java
│       │   ├── config/MybatisPlusConfig.java        # 分页插件
│       │   ├── config/JwtProperties.java            # ticket.jwt.* 绑定
│       │   ├── config/JwtConfig.java                # JwtUtil 的 @Bean 装配点
│       │   ├── config/PasswordEncoderConfig.java    # BCrypt
│       │   ├── entity/User.java
│       │   ├── entity/Account.java
│       │   ├── mapper/UserMapper.java
│       │   ├── mapper/AccountMapper.java            # 含条件 UPDATE 的扣减方法
│       │   ├── dto/RegisterRequest.java
│       │   ├── dto/LoginRequest.java
│       │   ├── dto/LoginResponse.java
│       │   ├── dto/ProfileResponse.java
│       │   ├── dto/AccountResponse.java
│       │   ├── dto/AmountRequest.java
│       │   ├── security/JwtUtil.java                # 签发与校验，唯一接触 jjwt 的类
│       │   ├── service/AuthService.java             # 注册 / 登录 / 资料
│       │   ├── service/AccountService.java          # 冻结 / 实扣 / 解冻
│       │   ├── controller/AuthController.java       # 注册、登录
│       │   ├── controller/UserController.java       # profile，演示 UserContext
│       │   └── controller/AccountController.java    # 内部接口
│       ├── main/resources/application.yml
│       └── test/java/com/ticketcloud/user/
│           ├── security/JwtUtilTest.java
│           ├── service/AuthServiceTest.java
│           └── service/AccountServiceTest.java
├── ticket-movie-service/
│   └── src/
│       ├── main/java/com/ticketcloud/movie/
│       │   ├── MovieServiceApplication.java
│       │   ├── config/MybatisPlusConfig.java
│       │   ├── entity/{Movie,Cinema,Schedule}.java
│       │   ├── mapper/{MovieMapper,CinemaMapper,ScheduleMapper}.java
│       │   ├── dto/ScheduleDetail.java              # 场次 + 影片 + 影院 的聚合视图
│       │   ├── service/MovieService.java
│       │   ├── service/ScheduleService.java
│       │   └── controller/{MovieController,ScheduleController}.java
│       ├── main/resources/application.yml
│       └── test/java/com/ticketcloud/movie/service/ScheduleServiceTest.java
└── ticket-seat-service/
    └── src/
        ├── main/java/com/ticketcloud/seat/
        │   ├── SeatServiceApplication.java
        │   ├── config/MybatisPlusConfig.java
        │   ├── config/SeatLockProperties.java       # ticket.seat.lock-ttl-minutes
        │   ├── entity/Seat.java
        │   ├── mapper/SeatMapper.java
        │   ├── dto/{SeatMapResponse,LockSeatRequest,SeatView}.java
        │   ├── service/SeatMapService.java          # 座位图查询
        │   ├── service/SeatLockService.java         # 核心：Redisson 占位 + 落库 + 回滚
        │   └── controller/SeatController.java
        ├── main/resources/application.yml
        └── test/java/com/ticketcloud/seat/service/SeatLockServiceTest.java
```

**为什么 `SeatLockService` 单独一个类而不是塞进 `SeatService`**：它是全项目并发正确性最关键的一段代码（占位与落库之间的一致性），值得单独一个文件、单独一组测试。座位图查询是纯读，和它没有共享状态。

---

## 任务 1：user-service 骨架与注册登录

**文件：**
- 创建：`ticket-user-service/pom.xml`
- 创建：`ticket-user-service/src/main/java/com/ticketcloud/user/UserServiceApplication.java`
- 创建：`ticket-user-service/src/main/resources/application.yml`
- 创建：`.../config/MybatisPlusConfig.java`、`.../config/JwtProperties.java`、`.../config/JwtConfig.java`、`.../config/PasswordEncoderConfig.java`
- 创建：`.../entity/User.java`、`.../entity/Account.java`
- 创建：`.../mapper/UserMapper.java`、`.../mapper/AccountMapper.java`
- 创建：`.../security/JwtUtil.java`
- 创建：`.../service/AuthService.java`、`.../controller/AuthController.java`
- 创建：`.../dto/RegisterRequest.java`、`LoginRequest.java`、`LoginResponse.java`、`ProfileResponse.java`
- 创建：`.../controller/UserController.java`
- 测试：`.../test/java/com/ticketcloud/user/security/JwtUtilTest.java`
- 测试：`.../test/java/com/ticketcloud/user/service/AuthServiceTest.java`

- [x] **步骤 1：把新模块加进父 POM 的 modules**

修改 `ticket_cloud/pom.xml`，在 `<modules>` 里追加：

```xml
  <modules>
    <module>ticket-common</module>
    <module>ticket-user-service</module>
  </modules>
```

**顺序有意义**：`ticket-common` 在前，其他模块依赖它。Maven 会按依赖关系重排，但显式写清楚更不容易看错。

- [x] **步骤 2：编写 user-service 的 pom.xml**

创建 `ticket-user-service/pom.xml`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>com.ticketcloud</groupId>
    <artifactId>ticket-cloud</artifactId>
    <version>1.0.0-SNAPSHOT</version>
  </parent>

  <artifactId>ticket-user-service</artifactId>
  <name>ticket-user-service</name>
  <description>用户、登录、账户余额</description>

  <dependencies>
    <dependency>
      <groupId>com.ticketcloud</groupId>
      <artifactId>ticket-common</artifactId>
      <version>1.0.0-SNAPSHOT</version>
    </dependency>

    <!-- ticket-common 里的 Web 依赖是 optional 的，不传递，所以这里必须自己声明 -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>

    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
    </dependency>

    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
    </dependency>
    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-jsqlparser</artifactId>
    </dependency>
    <dependency>
      <groupId>com.mysql</groupId>
      <artifactId>mysql-connector-j</artifactId>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-api</artifactId>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-impl</artifactId>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-jackson</artifactId>
      <scope>runtime</scope>
    </dependency>

    <!-- 只取 BCryptPasswordEncoder，不引入完整 Spring Security -->
    <dependency>
      <groupId>org.springframework.security</groupId>
      <artifactId>spring-security-crypto</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [x] **步骤 3：编写启动类与配置**

创建 `ticket-user-service/src/main/java/com/ticketcloud/user/UserServiceApplication.java`：

```java
package com.ticketcloud.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 三个注解缺一不可，都有具体的失败症状：
 *
 * scanBasePackages —— 必须比包声明宽一层到 com.ticketcloud。
 *     否则 ticket-common 里的 GlobalExceptionHandler（在 com.ticketcloud.common.exception）
 *     不会被扫描到，业务异常会兜底成 500，而日志里看不出是扫描范围的问题。
 *
 * ConfigurationPropertiesScan —— 扫描 @ConfigurationProperties 类。
 *     JwtProperties 上只有 @ConfigurationProperties、没有 @Component，
 *     不加这个注解它就是个普通类，注入时会报 "no qualifying bean"。
 *
 * MapperScan —— 扫描 Mapper 接口。
 *     漏了会在启动时报 "Consider defining a bean of type '...Mapper'"，
 *     那个报错完全不提扫描配置。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.user.config")
@MapperScan("com.ticketcloud.user.mapper")
public class UserServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }
}
```

创建 `ticket-user-service/src/main/java/com/ticketcloud/user/config/MybatisPlusConfig.java`：

```java
package com.ticketcloud.user.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 分页插件。注意 mybatis-plus-jsqlparser 这个依赖不能删 ——
 * PaginationInnerInterceptor 依赖它，删了会在启动时报 ClassNotFoundException，
 * 而报错信息指向的是内部分页逻辑，看不出是缺依赖。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
```

创建 `ticket-user-service/src/main/resources/application.yml`：

```yaml
server:
  port: 8081

spring:
  application:
    name: ticket-user-service
  datasource:
    # 127.0.0.1 而不是 localhost —— 见规格里 Netty DNS 那条：本机 DNS 候选里
    # 有 VMware 的死地址，用主机名会间歇性卡 20 秒。
    url: jdbc:mysql://127.0.0.1:3307/ticket_user?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    username: ticket
    password: ticket123
    driver-class-name: com.mysql.cj.jdbc.Driver
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        # 必须显式指定注册 IP，否则 Nacos 会自动选网卡
        ip: 127.0.0.1

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto

ticket:
  jwt:
    # 本地开发密钥。长度必须 >= 32 字节，否则 HMAC-SHA256 会抛 WeakKeyException。
    # 生产环境必须换成强随机值，且不要放在代码库里。
    secret: ticket-cloud-local-dev-secret-key-please-change-in-production
    expire-minutes: 120
  account:
    # 新注册用户的初始余额，方便你直接测试下单
    initial-balance: 1000.00
```

创建 `ticket-user-service/src/main/java/com/ticketcloud/user/config/JwtProperties.java`：

```java
package com.ticketcloud.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 用 @ConfigurationProperties 而不是散落的 @Value ——
 * 配置项的默认值和校验集中在一处，改错了只有一个地方要看。
 */
@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** HMAC-SHA256 密钥，必须 >= 32 字节 */
    private String secret;

    /** 有效期（分钟），默认 120 */
    private long expireMinutes = 120;

    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }

    public long getExpireMinutes() { return expireMinutes; }
    public void setExpireMinutes(long expireMinutes) { this.expireMinutes = expireMinutes; }
}
```

（`UserServiceApplication` 上的三个注解在任务 1 步骤 3 已写全，此处无需改动。）

- [x] **步骤 4：编写实体与 Mapper**

创建 `.../entity/User.java`：

```java
package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** user 是 MySQL 保留字，@TableName 必须带反引号，否则 SQL 语法错误。 */
@TableName("`user`")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String password;
    private String nickname;
    private String phone;
    private Integer status;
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
```

创建 `.../entity/Account.java`：

```java
package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("account")
public class Account {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 可用余额 */
    private BigDecimal balance;
    /** 冻结余额 */
    private BigDecimal frozenBalance;
    private Integer version;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getBalance() { return balance; }
    public void setBalance(BigDecimal balance) { this.balance = balance; }
    public BigDecimal getFrozenBalance() { return frozenBalance; }
    public void setFrozenBalance(BigDecimal frozenBalance) { this.frozenBalance = frozenBalance; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
```

创建 `.../mapper/UserMapper.java`：

```java
package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.User;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserMapper extends BaseMapper<User> {
}
```

创建 `.../mapper/AccountMapper.java`：

```java
package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.Account;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

@Mapper
public interface AccountMapper extends BaseMapper<Account> {

    /**
     * 冻结：可用余额转冻结余额。
     *
     * 用【条件 UPDATE】而不是「查出来判断再写回」——后者在并发下会超卖。
     * WHERE 里的 balance >= amount 是原子性的检查，返回 0 就代表余额不足，
     * 这是本方法唯一的「失败」信号，调用方必须判返回值。
     */
    @Update("UPDATE account SET balance = balance - #{amount}, " +
            "frozen_balance = frozen_balance + #{amount} " +
            "WHERE user_id = #{userId} AND balance >= #{amount}")
    int freeze(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 冻结转实扣（支付成功后调用）。冻结余额不足说明状态异常，返回 0。
     */
    @Update("UPDATE account SET frozen_balance = frozen_balance - #{amount} " +
            "WHERE user_id = #{userId} AND frozen_balance >= #{amount}")
    int deductFrozen(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 解冻（订单取消或超时关单时调用）。
     */
    @Update("UPDATE account SET frozen_balance = frozen_balance - #{amount}, " +
            "balance = balance + #{amount} " +
            "WHERE user_id = #{userId} AND frozen_balance >= #{amount}")
    int unfreeze(@Param("userId") Long userId, @Param("amount") BigDecimal amount);
}
```

- [x] **步骤 5：编写 JwtUtil 的失败测试**

创建 `ticket-user-service/src/test/java/com/ticketcloud/user/security/JwtUtilTest.java`：

```java
package com.ticketcloud.user.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilTest {

    private static final String SECRET = "ticket-cloud-local-dev-secret-key-please-change-in-production";
    private final JwtUtil jwtUtil = new JwtUtil(SECRET, 120);

    @Test
    void generate_then_parse_round_trips_user_id_and_username() {
        String token = jwtUtil.generate(42L, "alice", List.of("order:create"));

        Claims claims = jwtUtil.parse(token);
        assertEquals("42", claims.getSubject());
        assertEquals("alice", claims.get("username", String.class));
        assertEquals(List.of("order:create"), claims.get("perms", List.class));
    }

    @Test
    void parse_rejects_token_signed_with_another_key() {
        JwtUtil other = new JwtUtil("another-secret-key-that-is-long-enough-for-hmac-256!!", 120);
        String foreign = other.generate(1L, "bob", List.of());

        assertThrows(JwtException.class, () -> jwtUtil.parse(foreign));
    }

    @Test
    void parse_rejects_garbage() {
        assertThrows(JwtException.class, () -> jwtUtil.parse("not.a.jwt"));
    }

    @Test
    void expired_token_is_rejected() {
        JwtUtil shortLived = new JwtUtil(SECRET, -1);   // 已过期
        String token = shortLived.generate(1L, "alice", List.of());

        assertThrows(JwtException.class, () -> jwtUtil.parse(token));
    }

    @Test
    void short_secret_is_rejected_at_construction() {
        // HMAC-SHA256 要求密钥 >= 256 位，短密钥必须在构造时就炸，
        // 而不是等到第一次签发 token 才炸
        assertThrows(Exception.class, () -> new JwtUtil("too-short", 120));
    }
}
```

- [x] **步骤 6：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test -Dtest=JwtUtilTest
```
预期：FAIL，编译错误「找不到符号: 类 JwtUtil」。

- [x] **步骤 7：编写 JwtUtil**

创建 `.../security/JwtUtil.java`：

```java
package com.ticketcloud.user.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.List;

/**
 * 全项目唯一接触 jjwt 的类。
 *
 * 密钥在构造时就建成 SecretKey（Keys.hmacShaKeyFor 会对过短的密钥抛
 * WeakKeyException）——这样配置写错会在【启动时】失败，而不是等第一个用户
 * 登录时才在运行期炸。
 *
 * 【刻意不加 @Component】：构造器要的是 String 和 long，Spring 没法自动装配
 * 这两个类型。装配交给 JwtConfig 里的 @Bean 方法，从 JwtProperties 取配置。
 * 手工 new 的单元测试因此也不受 Spring 影响。
 */
public class JwtUtil {

    private final SecretKey key;
    private final long expireMillis;

    public JwtUtil(String secret, long expireMinutes) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireMillis = Duration.ofMinutes(expireMinutes).toMillis();
    }

    public String generate(Long userId, String username, List<String> perms) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("perms", perms)
                .issuedAt(new Date(now))
                .expiration(new Date(now + expireMillis))
                .signWith(key)
                .compact();
    }

    /**
     * 解析并校验签名与有效期。任何问题都抛 JwtException（或其子类），
     * 调用方不需要区分「签名错」「过期」「格式错」——对用户而言都是「请重新登录」。
     */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
```

创建 `.../config/JwtConfig.java`：

```java
package com.ticketcloud.user.config;

import com.ticketcloud.user.security.JwtUtil;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * JwtUtil 的装配点。
 *
 * 单独一个配置类，是为了让 JwtUtil 保持「就是个普通类」——
 * 单元测试可以直接 new 它，不用起 Spring 容器。
 */
@Configuration
public class JwtConfig {

    @Bean
    public JwtUtil jwtUtil(JwtProperties props) {
        return new JwtUtil(props.getSecret(), props.getExpireMinutes());
    }
}
```

**这里给 `JwtUtil` 加 `@Component` 是行不通的**：它的构造器要的是 `String` 和 `long`，Spring 不会去猜这两个值该从哪来，启动时会报 `UnsatisfiedDependencyException`。必须由一个 `@Bean` 方法显式地把它接起来。

- [x] **步骤 8：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test -Dtest=JwtUtilTest
```
预期：PASS，5 个测试全绿。

- [x] **步骤 9：编写 AuthService 的失败测试**

创建 `.../dto/RegisterRequest.java`：

```java
package com.ticketcloud.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class RegisterRequest {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 32, message = "用户名长度需在 3-32 之间")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 64, message = "密码长度需在 6-64 之间")
    private String password;

    private String nickname;
    private String phone;

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
}
```

创建 `.../dto/LoginRequest.java`：

```java
package com.ticketcloud.user.dto;

import jakarta.validation.constraints.NotBlank;

public class LoginRequest {

    @NotBlank(message = "用户名不能为空")
    private String username;

    @NotBlank(message = "密码不能为空")
    private String password;

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
}
```

创建 `.../dto/LoginResponse.java`：

```java
package com.ticketcloud.user.dto;

public class LoginResponse {

    private String token;
    private Long userId;
    private String username;
    private String nickname;

    public LoginResponse() {}

    public LoginResponse(String token, Long userId, String username, String nickname) {
        this.token = token;
        this.userId = userId;
        this.username = username;
        this.nickname = nickname;
    }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
}
```

创建 `ticket-user-service/src/test/java/com/ticketcloud/user/service/AuthServiceTest.java`：

```java
package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.dto.LoginResponse;
import com.ticketcloud.user.dto.RegisterRequest;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 不连库、不连网、不起 Spring 容器 —— mapper 全部 mock。
 */
class AuthServiceTest {

    private UserMapper userMapper;
    private AccountMapper accountMapper;
    private AuthService authService;

    private static final String SECRET = "ticket-cloud-local-dev-secret-key-please-change-in-production";

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        accountMapper = mock(AccountMapper.class);
        authService = new AuthService(
                userMapper,
                accountMapper,
                new JwtUtil(SECRET, 120),
                new BCryptPasswordEncoder(),
                new BigDecimal("1000.00"));
    }

    @Test
    void register_rejects_duplicate_username() {
        when(userMapper.selectCount(any())).thenReturn(1L);

        RegisterRequest req = new RegisterRequest();
        req.setUsername("alice");
        req.setPassword("123456");

        BusinessException e = assertThrows(BusinessException.class, () -> authService.register(req));
        assertTrue(e.getMessage().contains("已被占用"));
        // 重名时绝不能落库
        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    void register_hashes_password_and_creates_account_with_initial_balance() {
        when(userMapper.selectCount(any())).thenReturn(0L);

        RegisterRequest req = new RegisterRequest();
        req.setUsername("carol");
        req.setPassword("plain123");
        req.setNickname("卡罗尔");

        authService.register(req);

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(userCaptor.capture());
        User saved = userCaptor.getValue();
        assertEquals("carol", saved.getUsername());
        // 明文绝不能入库
        assertNotEquals("plain123", saved.getPassword());
        assertTrue(saved.getPassword().startsWith("$2"));   // BCrypt 前缀

        ArgumentCaptor<Account> accountCaptor = ArgumentCaptor.forClass(Account.class);
        verify(accountMapper).insert(accountCaptor.capture());
        Account account = accountCaptor.getValue();
        assertEquals(new BigDecimal("1000.00"), account.getBalance());
        assertEquals(BigDecimal.ZERO, account.getFrozenBalance());

        // 账户余额是对外可见的，不能为 null —— 建表默认值在 mock 下不会生效，
        // 所以业务代码必须显式设置
        assertNotNull(account.getBalance());
    }

    @Test
    void login_rejects_wrong_password() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(1L);
        u.setUsername("alice");
        u.setPassword(encoder.encode("correct"));
        when(userMapper.selectOne(any())).thenReturn(u);

        LoginRequestStub req = new LoginRequestStub("alice", "wrong");

        BusinessException e = assertThrows(BusinessException.class, () -> authService.login(req.username(), req.password()));
        // 用户名错和密码错的提示必须一致，否则等于给攻击者做了用户名枚举
        assertTrue(e.getMessage().contains("用户名或密码错误"));
    }

    @Test
    void login_rejects_unknown_username_with_the_same_message() {
        when(userMapper.selectOne(any())).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.login("nobody", "whatever"));
        assertTrue(e.getMessage().contains("用户名或密码错误"));
    }

    @Test
    void login_issues_token_carrying_user_id() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(7L);
        u.setUsername("alice");
        u.setNickname("爱丽丝");
        u.setPassword(encoder.encode("123456"));
        when(userMapper.selectOne(any())).thenReturn(u);

        LoginResponse resp = authService.login("alice", "123456");

        assertEquals(7L, resp.getUserId());
        assertEquals("alice", resp.getUsername());
        assertNotNull(resp.getToken());

        JwtUtil jwtUtil = new JwtUtil(SECRET, 120);
        assertEquals("7", jwtUtil.parse(resp.getToken()).getSubject());
    }

    @Test
    void login_rejects_disabled_account() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(9L);
        u.setUsername("frozen");
        u.setPassword(encoder.encode("123456"));
        u.setStatus(0);                       // 已禁用
        when(userMapper.selectOne(any())).thenReturn(u);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.login("frozen", "123456"));
        assertFalse(e.getMessage().contains("密码"));
    }

    /** 测试内部用的小载体，避免把 LoginRequest 的属性暴露成可变状态 */
    private record LoginRequestStub(String username, String password) {}
}
```

- [x] **步骤 10：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test -Dtest=AuthServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 AuthService」。

- [x] **步骤 11：编写 AuthService**

创建 `.../service/AuthService.java`：

```java
package com.ticketcloud.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.user.dto.LoginResponse;
import com.ticketcloud.user.dto.RegisterRequest;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.security.JwtUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class AuthService {

    /** 用户名不存在与密码错误共用同一句提示，避免用户名枚举 */
    private static final String BAD_CREDENTIALS = "用户名或密码错误";

    private final UserMapper userMapper;
    private final AccountMapper accountMapper;
    private final JwtUtil jwtUtil;
    private final PasswordEncoder passwordEncoder;
    private final BigDecimal initialBalance;

    public AuthService(UserMapper userMapper,
                       AccountMapper accountMapper,
                       JwtUtil jwtUtil,
                       PasswordEncoder passwordEncoder,
                       @Value("${ticket.account.initial-balance:0}") BigDecimal initialBalance) {
        this.userMapper = userMapper;
        this.accountMapper = accountMapper;
        this.jwtUtil = jwtUtil;
        this.passwordEncoder = passwordEncoder;
        this.initialBalance = initialBalance;
    }

    /**
     * 注册。用户与账户必须在同一个本地事务里 —— 只建了用户没建账户，
     * 该用户之后所有涉及余额的操作都会 NPE。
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
        user.setNickname(req.getNickname() == null ? req.getUsername() : req.getNickname());
        user.setPhone(req.getPhone());
        user.setStatus(1);
        userMapper.insert(user);

        Account account = new Account();
        account.setUserId(user.getId());
        account.setBalance(initialBalance);
        account.setFrozenBalance(BigDecimal.ZERO);
        account.setVersion(0);
        accountMapper.insert(account);

        return user.getId();
    }

    public LoginResponse login(String username, String password) {
        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));

        // 注意顺序：用户名不存在时也要走一次密码校验的成本，
        // 但这里为了可读性先判空，实际项目里如果你在意时序攻击可以对齐两者的耗时
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BusinessException(ResultCode.FORBIDDEN, "账号已被禁用，请联系管理员");
        }

        String token = jwtUtil.generate(user.getId(), user.getUsername(), List.of());
        return new LoginResponse(token, user.getId(), user.getUsername(), user.getNickname());
    }
}
```

创建 `.../config/PasswordEncoderConfig.java`：

```java
package com.ticketcloud.user.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class PasswordEncoderConfig {

    /**
     * 只引入 spring-security-crypto 取 BCrypt，不引完整的 Spring Security ——
     * 后者一进来就会自动开启整套过滤器链，把我们的接口全拦成 401，
     * 而那套默认行为和本项目的「网关统一鉴权」是冲突的。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
```

- [x] **步骤 12：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test
```
预期：PASS，JwtUtilTest 5 个 + AuthServiceTest 8 个 = 13 个全绿。

- [x] **步骤 13：编写 Controller（含演示 UserContext 的 profile 端点）**

创建 `.../controller/AuthController.java`：

```java
package com.ticketcloud.user.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.LoginRequest;
import com.ticketcloud.user.dto.LoginResponse;
import com.ticketcloud.user.dto.RegisterRequest;
import com.ticketcloud.user.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/user")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public Result<Long> register(@Valid @RequestBody RegisterRequest req) {
        return Result.success(authService.register(req));
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest req) {
        return Result.success(authService.login(req.getUsername(), req.getPassword()));
    }
}
```

创建 `.../dto/ProfileResponse.java`：

```java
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
```

创建 `.../controller/UserController.java`：

```java
package com.ticketcloud.user.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.ProfileResponse;
import com.ticketcloud.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 需要身份的端点。
 *
 * 这是计划 2 里唯一用到 UserContext 的地方，它演示了本项目的身份传递机制：
 * Controller **不解析 JWT**，只从 X-User-Id 请求头读。那个头由网关写入
 * （计划 3 实现）。现在没有网关，所以要人工带上这个头才能访问。
 */
@RestController
@RequestMapping("/api/user")
public class UserController {

    private final AuthService authService;

    public UserController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/profile")
    public Result<ProfileResponse> profile(HttpServletRequest request) {
        // 取不到会抛 BusinessException(UNAUTHORIZED)，由 GlobalExceptionHandler 兜底成 401
        Long userId = UserContext.requireUserId(request);
        return Result.success(authService.getProfile(userId));
    }
}
```

在 `AuthService` 里补上 `getProfile`：

```java
    public ProfileResponse getProfile(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }
        return new ProfileResponse(user.getId(), user.getUsername(), user.getNickname(), user.getPhone());
    }
```

并在 `AuthServiceTest` 里补一个测试（与已有测试并列，不影响既有断言）：

```java
    @Test
    void get_profile_rejects_unknown_user() {
        when(userMapper.selectById(999L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> authService.getProfile(999L));
    }

    @Test
    void get_profile_returns_basic_fields() {
        User u = new User();
        u.setId(1L);
        u.setUsername("alice");
        u.setNickname("爱丽丝");
        u.setPhone("13800000001");
        when(userMapper.selectById(1L)).thenReturn(u);

        var p = authService.getProfile(1L);
        assertEquals("alice", p.getUsername());
        assertEquals("爱丽丝", p.getNickname());
    }
```

- [x] **步骤 14：启动服务并冒烟**

先确认中间件在跑（计划 1 的成果）：
```bash
docker ps --filter "name=tc-mysql" --filter "name=tc-nacos" --format "{{.Names}} {{.Status}}"
```
预期：两个都是 Up。

启动服务（新开一个终端，或让它在后台跑）：
```bash
cd /c/java/workspace/AICoding/ticket_cloud/ticket-user-service && mvn spring-boot:run
```
预期日志里出现 `Tomcat started on port 8081` 和 Nacos 注册成功的行。

冒烟（另开一个 Git Bash）：
```bash
# 登录种子用户 alice（密码 123456，种子数据里已有）
curl -s -X POST http://127.0.0.1:8081/api/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"123456"}'
```
预期：`{"code":200,"message":"操作成功","data":{"token":"eyJ...","userId":1,"username":"alice","nickname":"爱丽丝"}}`

```bash
# 密码错误 —— 必须返回同样的提示
curl -s -X POST http://127.0.0.1:8081/api/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"wrong"}'
```
预期：`{"code":401,"message":"用户名或密码错误","data":null}`

```bash
# 注册新用户
curl -s -X POST http://127.0.0.1:8081/api/user/register \
  -H "Content-Type: application/json" \
  -d '{"username":"dave","password":"123456","nickname":"Dave"}'
```
预期：`{"code":200,...,"data":3}`（返回新用户 id）

```bash
# 重复注册
curl -s -X POST http://127.0.0.1:8081/api/user/register \
  -H "Content-Type: application/json" \
  -d '{"username":"dave","password":"123456"}'
```
预期：`{"code":400,"message":"用户名已被占用","data":null}`

```bash
# 带身份访问 profile —— 模拟网关注入的请求头
curl -s http://127.0.0.1:8081/api/user/profile -H "X-User-Id: 1"
```
预期：`{"code":200,...,"data":{"userId":1,"username":"alice","nickname":"爱丽丝","phone":"13800000001"}}`

```bash
# 不带请求头 —— 必须 401，而不是 500
curl -s http://127.0.0.1:8081/api/user/profile
```
预期：`{"code":401,"message":"缺少用户身份，请重新登录","data":null}`

**这一条很重要**：它验证的是 `ticket-common` 里的 `UserContext` 和 `GlobalExceptionHandler` 真的被装配上了。如果返回 500，说明启动类的 `scanBasePackages` 没配到 `com.ticketcloud`。

**如果 Nacos 注册失败**：日志里会有 `failed to req API:/nacos/v1/ns/instance` 之类的行。检查 `docker ps` 里 `tc-nacos` 是否 Up，以及 application.yml 里的 `server-addr` 是不是 `127.0.0.1:8848`。

- [ ] ~~**步骤 15：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-user-service/
git commit -m "feat(user): add user service skeleton with register and login"
```

---

## 任务 2：user-service 账户余额（冻结 / 实扣 / 解冻）

**文件：**
- 创建：`.../dto/AccountResponse.java`
- 创建：`.../dto/AmountRequest.java`
- 创建：`.../service/AccountService.java`
- 创建：`.../controller/AccountController.java`
- 修改：`.../mapper/AccountMapper.java`（任务 1 已写好三个条件 UPDATE，本任务直接用）
- 测试：`.../test/java/com/ticketcloud/user/service/AccountServiceTest.java`

**这三个方法为什么不是普通 CRUD**：它们是「下单扣钱」这条链路的三个状态转换，对应 `PENDING_PAYMENT → PAID → COMPLETED/CANCELLED`。金额必须守恒——任何一步算错都意味着用户的钱莫名其妙多了或少了，而且**在计划 4 接入 Seata 之后，这三个方法会成为分布式事务的分支**，所以它们现在就要写得能被反向补偿（即：`unfreeze` 必须精确抵消 `freeze`）。

- [x] **步骤 1：编写失败的测试**

创建 `.../dto/AmountRequest.java`：

```java
package com.ticketcloud.user.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public class AmountRequest {

    @NotNull(message = "userId 不能为空")
    private Long userId;

    @NotNull(message = "金额不能为空")
    @DecimalMin(value = "0.01", message = "金额必须大于 0")
    private BigDecimal amount;

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
```

创建 `.../dto/AccountResponse.java`：

```java
package com.ticketcloud.user.dto;

import java.math.BigDecimal;

public class AccountResponse {

    private Long userId;
    private BigDecimal balance;
    private BigDecimal frozenBalance;

    public AccountResponse() {}

    public AccountResponse(Long userId, BigDecimal balance, BigDecimal frozenBalance) {
        this.userId = userId;
        this.balance = balance;
        this.frozenBalance = frozenBalance;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getBalance() { return balance; }
    public void setBalance(BigDecimal balance) { this.balance = balance; }
    public BigDecimal getFrozenBalance() { return frozenBalance; }
    public void setFrozenBalance(BigDecimal frozenBalance) { this.frozenBalance = frozenBalance; }
}
```

创建 `ticket-user-service/src/test/java/com/ticketcloud/user/service/AccountServiceTest.java`：

```java
package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.mapper.AccountMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AccountServiceTest {

    private AccountMapper accountMapper;
    private AccountService accountService;

    @BeforeEach
    void setUp() {
        accountMapper = mock(AccountMapper.class);
        accountService = new AccountService(accountMapper);
    }

    @Test
    void freeze_rejects_when_balance_insufficient() {
        // 条件 UPDATE 影响 0 行 = 余额不足
        when(accountMapper.freeze(eq(1L), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> accountService.freeze(1L, new BigDecimal("500.00")));
        assertTrue(e.getMessage().contains("余额不足"));
    }

    @Test
    void freeze_succeeds_when_update_affected_one_row() {
        when(accountMapper.freeze(eq(1L), any())).thenReturn(1);

        assertDoesNotThrow(() -> accountService.freeze(1L, new BigDecimal("100.00")));
        verify(accountMapper).freeze(1L, new BigDecimal("100.00"));
    }

    @Test
    void deduct_frozen_rejects_when_frozen_balance_insufficient() {
        when(accountMapper.deductFrozen(eq(1L), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> accountService.deductFrozen(1L, new BigDecimal("100.00")));
        assertTrue(e.getMessage().contains("冻结余额"));
    }

    @Test
    void unfreeze_rejects_when_frozen_balance_insufficient() {
        when(accountMapper.unfreeze(eq(1L), any())).thenReturn(0);

        assertThrows(BusinessException.class,
                () -> accountService.unfreeze(1L, new BigDecimal("100.00")));
    }

    @Test
    void freeze_then_unfreeze_is_amount_neutral() {
        // 这是最关键的一条：freeze 和 unfreeze 必须精确互逆。
        // 用一个真实的账本模型验证两个方向上的金额都回到原位。
        BigDecimal start = new BigDecimal("1000.00");
        BigDecimal amount = new BigDecimal("88.00");

        BigDecimal balanceAfterFreeze = start.subtract(amount);
        BigDecimal frozenAfterFreeze = BigDecimal.ZERO.add(amount);

        BigDecimal balanceAfterUnfreeze = balanceAfterFreeze.add(amount);
        BigDecimal frozenAfterUnfreeze = frozenAfterFreeze.subtract(amount);

        assertEquals(0, start.compareTo(balanceAfterUnfreeze));
        assertEquals(0, BigDecimal.ZERO.compareTo(frozenAfterUnfreeze));

        // 同时确认服务层确实把金额原样传给了 mapper（没有自作主张做加减）
        when(accountMapper.freeze(eq(1L), any())).thenReturn(1);
        when(accountMapper.unfreeze(eq(1L), any())).thenReturn(1);
        accountService.freeze(1L, amount);
        accountService.unfreeze(1L, amount);
        verify(accountMapper).freeze(1L, amount);
        verify(accountMapper).unfreeze(1L, amount);
    }

    @Test
    void get_account_rejects_unknown_user() {
        when(accountMapper.selectOne(any())).thenReturn(null);

        assertThrows(BusinessException.class, () -> accountService.getAccount(999L));
    }

    @Test
    void get_account_returns_balance_and_frozen() {
        Account a = new Account();
        a.setUserId(1L);
        a.setBalance(new BigDecimal("912.00"));
        a.setFrozenBalance(new BigDecimal("88.00"));
        when(accountMapper.selectOne(any())).thenReturn(a);

        var resp = accountService.getAccount(1L);
        assertEquals(0, new BigDecimal("912.00").compareTo(resp.getBalance()));
        assertEquals(0, new BigDecimal("88.00").compareTo(resp.getFrozenBalance()));
    }
}
```

- [x] **步骤 2：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test -Dtest=AccountServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 AccountService」。

- [x] **步骤 3：编写 AccountService**

创建 `.../service/AccountService.java`：

```java
package com.ticketcloud.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.user.dto.AccountResponse;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.mapper.AccountMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 账户余额的三个状态转换。
 *
 * 全部走条件 UPDATE（见 AccountMapper），不用「查出来判断再写回」——
 * 后者在并发下会超卖。判断余额是否够，唯一可靠的依据是 UPDATE 的影响行数。
 *
 * 这三个方法不标 @Transactional：单个 UPDATE 语句本身就是原子的，
 * 加事务只会多一层无谓的开销。等计划 4 接入 Seata 时，它们会被包进
 * order-service 发起的全局事务里，届时由 TC 协调回滚。
 */
@Service
public class AccountService {

    private final AccountMapper accountMapper;

    public AccountService(AccountMapper accountMapper) {
        this.accountMapper = accountMapper;
    }

    /** 冻结：可用余额 → 冻结余额。下单时调用。 */
    public void freeze(Long userId, BigDecimal amount) {
        int rows = accountMapper.freeze(userId, amount);
        if (rows == 0) {
            throw new BusinessException(ResultCode.INSUFFICIENT_BALANCE, "余额不足");
        }
    }

    /** 冻结转实扣。支付成功后调用。 */
    public void deductFrozen(Long userId, BigDecimal amount) {
        int rows = accountMapper.deductFrozen(userId, amount);
        if (rows == 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "冻结余额不足，订单状态异常");
        }
    }

    /** 解冻：冻结余额 → 可用余额。订单取消或超时关单时调用。 */
    public void unfreeze(Long userId, BigDecimal amount) {
        int rows = accountMapper.unfreeze(userId, amount);
        if (rows == 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "冻结余额不足，无法解冻");
        }
    }

    public AccountResponse getAccount(Long userId) {
        Account account = accountMapper.selectOne(
                Wrappers.<Account>lambdaQuery().eq(Account::getUserId, userId));
        if (account == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "账户不存在");
        }
        return new AccountResponse(account.getUserId(), account.getBalance(), account.getFrozenBalance());
    }
}
```

- [x] **步骤 4：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-user-service test
```
预期：PASS，累计 20 个测试全绿（JwtUtil 5 + AuthService 8 + AccountService 7）。

- [x] **步骤 5：编写 AccountController**

创建 `.../controller/AccountController.java`：

```java
package com.ticketcloud.user.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.AccountResponse;
import com.ticketcloud.user.dto.AmountRequest;
import com.ticketcloud.user.service.AccountService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 内部接口，供 order-service 通过 Feign 调用。
 *
 * 路径统一在 /api/account 下，与面向用户的 /api/user 分开 ——
 * 这样计划 3 配网关时可以只放行 /api/user/**，
 * 把 /api/account/** 留在内网（网关不做 StripPrefix，路径即边界）。
 */
@RestController
@RequestMapping("/api/account")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/freeze")
    public Result<Void> freeze(@Valid @RequestBody AmountRequest req) {
        accountService.freeze(req.getUserId(), req.getAmount());
        return Result.success();
    }

    @PostMapping("/deduct")
    public Result<Void> deductFrozen(@Valid @RequestBody AmountRequest req) {
        accountService.deductFrozen(req.getUserId(), req.getAmount());
        return Result.success();
    }

    @PostMapping("/unfreeze")
    public Result<Void> unfreeze(@Valid @RequestBody AmountRequest req) {
        accountService.unfreeze(req.getUserId(), req.getAmount());
        return Result.success();
    }

    @GetMapping("/{userId}")
    public Result<AccountResponse> get(@PathVariable Long userId) {
        return Result.success(accountService.getAccount(userId));
    }
}
```

- [x] **步骤 6：重启服务并冒烟**

重启 user-service，然后：

```bash
# 看 alice 的初始账户（种子数据给了 1000）
curl -s http://127.0.0.1:8081/api/account/1
```
预期：`{"code":200,...,"data":{"userId":1,"balance":1000.00,"frozenBalance":0.00}}`

```bash
# 冻结 88 元
curl -s -X POST http://127.0.0.1:8081/api/account/freeze \
  -H "Content-Type: application/json" -d '{"userId":1,"amount":88.00}'

# 再查 —— 可用应减少、冻结应增加，两者之和守恒
curl -s http://127.0.0.1:8081/api/account/1
```
预期：`balance: 912.00, frozenBalance: 88.00`（合计仍是 1000）

```bash
# 余额不足
curl -s -X POST http://127.0.0.1:8081/api/account/freeze \
  -H "Content-Type: application/json" -d '{"userId":1,"amount":99999.00}'
```
预期：`{"code":400,"message":"余额不足",...}`

```bash
# 解冻，回到初始状态
curl -s -X POST http://127.0.0.1:8081/api/account/unfreeze \
  -H "Content-Type: application/json" -d '{"userId":1,"amount":88.00}'
curl -s http://127.0.0.1:8081/api/account/1
```
预期：`balance: 1000.00, frozenBalance: 0.00`

**如果 `code` 是 500 而不是 400**：说明 `GlobalExceptionHandler` 没生效。检查 `ticket-user-service` 是否真的依赖到了 `ticket-common`（`mvn -pl ticket-user-service dependency:tree | grep ticket-common`），以及 `TicketFeignAutoConfiguration` 之外，`GlobalExceptionHandler` 是靠 `@RestControllerAdvice` 被组件扫描到的——它在 `com.ticketcloud.common` 包下，而启动类的扫描根是 `com.ticketcloud.user`。**需要在启动类上把扫描根提到 `com.ticketcloud`**：

```java
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
```

把它加上，否则 `GlobalExceptionHandler` 根本不会被注册。

- [ ] ~~**步骤 7：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-user-service/
git commit -m "feat(user): add account balance freeze/deduct/unfreeze"
```

---

## 任务 3：movie-service（影片与场次查询）

**文件：**
- 创建：`ticket-movie-service/pom.xml`
- 创建：`.../MovieServiceApplication.java`
- 创建：`.../config/MybatisPlusConfig.java`
- 创建：`.../entity/{Movie,Cinema,Schedule}.java`
- 创建：`.../mapper/{MovieMapper,CinemaMapper,ScheduleMapper}.java`
- 创建：`.../dto/ScheduleDetail.java`
- 创建：`.../service/MovieService.java`、`.../service/ScheduleService.java`
- 创建：`.../controller/MovieController.java`、`.../controller/ScheduleController.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/movie/service/ScheduleServiceTest.java`

**为什么这个服务没有写操作**：规格里它被定为纯只读（不参与分布式事务、没有 `undo_log` 表）。保持这一点很重要——一旦它开始写数据，就多了一个需要纳入 Seata 的分支。

- [x] **步骤 1：加进父 POM 的 modules**

```xml
    <module>ticket-movie-service</module>
```

- [x] **步骤 2：编写 pom.xml 与启动类**

`pom.xml` 与 `ticket-user-service` 的**完全相同**，除了：

```xml
  <artifactId>ticket-movie-service</artifactId>
  <description>影片、影院、场次查询（只读）</description>
```

并且**删掉 jjwt 与 spring-security-crypto 三/四个依赖**——movie-service 不签发也不校验 token，留着只会扩大攻击面。

创建 `.../MovieServiceApplication.java`：

```java
package com.ticketcloud.movie;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@MapperScan("com.ticketcloud.movie.mapper")
public class MovieServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(MovieServiceApplication.class, args);
    }
}
```

**注意 `scanBasePackages = "com.ticketcloud"`**——比包声明宽一层，否则 `ticket-common` 里的 `GlobalExceptionHandler`（在 `com.ticketcloud.common.exception`）不会被扫描到，异常会兜底成 500。

创建 `.../config/MybatisPlusConfig.java`：内容与 user-service 的相同，只把类上的 package 换成 `com.ticketcloud.movie.config`。

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8082

spring:
  application:
    name: ticket-movie-service
  datasource:
    url: jdbc:mysql://127.0.0.1:3307/ticket_movie?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    username: ticket
    password: ticket123
    driver-class-name: com.mysql.cj.jdbc.Driver
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto
```

- [x] **步骤 3：编写实体与 Mapper**

创建 `.../entity/Movie.java`：

```java
package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDate;

@TableName("movie")
public class Movie {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String title;
    private String director;
    private String actors;
    private Integer durationMin;
    private BigDecimal rating;
    private LocalDate releaseDate;
    private Integer status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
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

创建 `.../entity/Cinema.java`：

```java
package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("cinema")
public class Cinema {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String city;
    private String address;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
}
```

创建 `.../entity/Schedule.java`：

```java
package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("schedule")
public class Schedule {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long movieId;
    private Long cinemaId;
    private String hallName;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private BigDecimal price;
    private Integer status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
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

三个 Mapper 都是空接口，形如：

```java
package com.ticketcloud.movie.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.movie.entity.Movie;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MovieMapper extends BaseMapper<Movie> {
}
```

（`CinemaMapper`、`ScheduleMapper` 同理，只换实体类型。）

- [x] **步骤 4：编写 DTO**

创建 `.../dto/ScheduleDetail.java`：

```java
package com.ticketcloud.movie.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 场次的完整视图：场次本身 + 影片 + 影院。
 *
 * 三个来源拼成一个对象，是因为它们**总是一起被消费**：
 * 用户看场次时不可能不看是哪部片、哪家影院。分开返回只会让调用方
 * 多发两次请求，而每次请求都是一次网络往返。
 */
public class ScheduleDetail {

    private Long scheduleId;
    private String hallName;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private BigDecimal price;

    private Long movieId;
    private String movieTitle;
    private Integer durationMin;

    private Long cinemaId;
    private String cinemaName;
    private String cinemaAddress;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public String getHallName() { return hallName; }
    public void setHallName(String hallName) { this.hallName = hallName; }
    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Long getMovieId() { return movieId; }
    public void setMovieId(Long movieId) { this.movieId = movieId; }
    public String getMovieTitle() { return movieTitle; }
    public void setMovieTitle(String movieTitle) { this.movieTitle = movieTitle; }
    public Integer getDurationMin() { return durationMin; }
    public void setDurationMin(Integer durationMin) { this.durationMin = durationMin; }
    public Long getCinemaId() { return cinemaId; }
    public void setCinemaId(Long cinemaId) { this.cinemaId = cinemaId; }
    public String getCinemaName() { return cinemaName; }
    public void setCinemaName(String cinemaName) { this.cinemaName = cinemaName; }
    public String getCinemaAddress() { return cinemaAddress; }
    public void setCinemaAddress(String cinemaAddress) { this.cinemaAddress = cinemaAddress; }
}
```

- [x] **步骤 5：编写失败的测试**

创建 `ticket-movie-service/src/test/java/com/ticketcloud/movie/service/ScheduleServiceTest.java`：

```java
package com.ticketcloud.movie.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.mapper.CinemaMapper;
import com.ticketcloud.movie.mapper.MovieMapper;
import com.ticketcloud.movie.mapper.ScheduleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ScheduleServiceTest {

    private ScheduleMapper scheduleMapper;
    private MovieMapper movieMapper;
    private CinemaMapper cinemaMapper;
    private ScheduleService scheduleService;

    @BeforeEach
    void setUp() {
        scheduleMapper = mock(ScheduleMapper.class);
        movieMapper = mock(MovieMapper.class);
        cinemaMapper = mock(CinemaMapper.class);
        scheduleService = new ScheduleService(scheduleMapper, movieMapper, cinemaMapper);
    }

    @Test
    void get_detail_rejects_unknown_schedule() {
        when(scheduleMapper.selectById(999L)).thenReturn(null);

        assertThrows(BusinessException.class, () -> scheduleService.getDetail(999L));
    }

    @Test
    void get_detail_merges_schedule_movie_and_cinema() {
        Schedule s = new Schedule();
        s.setId(1L);
        s.setMovieId(1L);
        s.setCinemaId(1L);
        s.setHallName("1 号厅");
        s.setStartTime(LocalDateTime.of(2026, 11, 1, 10, 0));
        s.setEndTime(LocalDateTime.of(2026, 11, 1, 12, 49));
        s.setPrice(new BigDecimal("45.00"));
        s.setStatus(1);

        Movie m = new Movie();
        m.setId(1L);
        m.setTitle("星际穿越");
        m.setDurationMin(169);

        Cinema c = new Cinema();
        c.setId(1L);
        c.setName("万达影城（中关村店）");
        c.setAddress("海淀区中关村大街 1 号");

        when(scheduleMapper.selectById(1L)).thenReturn(s);
        when(movieMapper.selectById(1L)).thenReturn(m);
        when(cinemaMapper.selectById(1L)).thenReturn(c);

        ScheduleDetail d = scheduleService.getDetail(1L);

        assertEquals(1L, d.getScheduleId());
        assertEquals("星际穿越", d.getMovieTitle());
        assertEquals(169, d.getDurationMin());
        assertEquals("万达影城（中关村店）", d.getCinemaName());
        assertEquals(0, new BigDecimal("45.00").compareTo(d.getPrice()));
    }

    @Test
    void get_detail_tolerates_missing_movie_without_npe() {
        // 影片被删或未同步时，返回场次本身而不是整个接口 500
        Schedule s = new Schedule();
        s.setId(2L);
        s.setMovieId(99L);
        s.setCinemaId(1L);
        s.setPrice(new BigDecimal("55.00"));
        when(scheduleMapper.selectById(2L)).thenReturn(s);
        when(movieMapper.selectById(99L)).thenReturn(null);
        when(cinemaMapper.selectById(1L)).thenReturn(new Cinema());

        ScheduleDetail d = assertDoesNotThrow(() -> scheduleService.getDetail(2L));
        assertNull(d.getMovieTitle());
        assertEquals(2L, d.getScheduleId());
    }

    @Test
    void list_by_movie_returns_empty_list_not_null() {
        when(scheduleMapper.selectList(any())).thenReturn(java.util.List.of());

        var list = scheduleService.listByMovie(1L);
        assertNotNull(list);
        assertTrue(list.isEmpty());
    }
}
```

- [x] **步骤 6：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-movie-service test -Dtest=ScheduleServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 ScheduleService」。

- [x] **步骤 7：编写 Service 与 Controller**

创建 `.../service/ScheduleService.java`：

```java
package com.ticketcloud.movie.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.mapper.CinemaMapper;
import com.ticketcloud.movie.mapper.MovieMapper;
import com.ticketcloud.movie.mapper.ScheduleMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ScheduleService {

    private final ScheduleMapper scheduleMapper;
    private final MovieMapper movieMapper;
    private final CinemaMapper cinemaMapper;

    public ScheduleService(ScheduleMapper scheduleMapper,
                           MovieMapper movieMapper,
                           CinemaMapper cinemaMapper) {
        this.scheduleMapper = scheduleMapper;
        this.movieMapper = movieMapper;
        this.cinemaMapper = cinemaMapper;
    }

    public List<Schedule> listByMovie(Long movieId) {
        return scheduleMapper.selectList(
                Wrappers.<Schedule>lambdaQuery()
                        .eq(Schedule::getMovieId, movieId)
                        .eq(Schedule::getStatus, 1)
                        .orderByAsc(Schedule::getStartTime));
    }

    /**
     * 场次详情。
     *
     * 影片或影院查不到时【不抛异常】，只是对应字段留空 ——
     * 影片下架不等于场次不存在，把整个接口打成 500 反而让用户看不到场次。
     * 这里刻意不做「查不到就报错」，因为那是把数据同步问题转嫁给了终端用户。
     */
    public ScheduleDetail getDetail(Long scheduleId) {
        Schedule s = scheduleMapper.selectById(scheduleId);
        if (s == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }

        Movie m = s.getMovieId() == null ? null : movieMapper.selectById(s.getMovieId());
        Cinema c = s.getCinemaId() == null ? null : cinemaMapper.selectById(s.getCinemaId());

        ScheduleDetail d = new ScheduleDetail();
        d.setScheduleId(s.getId());
        d.setHallName(s.getHallName());
        d.setStartTime(s.getStartTime());
        d.setEndTime(s.getEndTime());
        d.setPrice(s.getPrice());

        if (m != null) {
            d.setMovieId(m.getId());
            d.setMovieTitle(m.getTitle());
            d.setDurationMin(m.getDurationMin());
        }
        if (c != null) {
            d.setCinemaId(c.getId());
            d.setCinemaName(c.getName());
            d.setCinemaAddress(c.getAddress());
        }
        return d;
    }
}
```

创建 `.../service/MovieService.java`：

```java
package com.ticketcloud.movie.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.mapper.MovieMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class MovieService {

    private final MovieMapper movieMapper;

    public MovieService(MovieMapper movieMapper) {
        this.movieMapper = movieMapper;
    }

    public List<Movie> listOnShow() {
        return movieMapper.selectList(
                Wrappers.<Movie>lambdaQuery()
                        .eq(Movie::getStatus, 1)
                        .orderByDesc(Movie::getRating));
    }

    public Movie getById(Long id) {
        Movie m = movieMapper.selectById(id);
        if (m == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影片不存在");
        }
        return m;
    }
}
```

创建 `.../controller/MovieController.java`：

```java
package com.ticketcloud.movie.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.service.MovieService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/movie")
public class MovieController {

    private final MovieService movieService;

    public MovieController(MovieService movieService) {
        this.movieService = movieService;
    }

    @GetMapping("/list")
    public Result<List<Movie>> list() {
        return Result.success(movieService.listOnShow());
    }

    @GetMapping("/{id}")
    public Result<Movie> detail(@PathVariable Long id) {
        return Result.success(movieService.getById(id));
    }
}
```

创建 `.../controller/ScheduleController.java`：

```java
package com.ticketcloud.movie.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.service.ScheduleService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/schedule")
public class ScheduleController {

    private final ScheduleService scheduleService;

    public ScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping("/list")
    public Result<List<Schedule>> list(@RequestParam Long movieId) {
        return Result.success(scheduleService.listByMovie(movieId));
    }

    /**
     * 场次详情。
     *
     * 这个端点是计划 4 里 Sentinel「热点参数限流」的落点：一部大片开票瞬间，
     * 所有请求都打在同一个 scheduleId 上。普通 QPS 限流会连带限死其他场次，
     * 热点参数限流只限这一个。此处先把它做成标准接口，限流后面再加。
     */
    @GetMapping("/{id}")
    public Result<ScheduleDetail> detail(@PathVariable Long id) {
        return Result.success(scheduleService.getDetail(id));
    }
}
```

- [x] **步骤 8：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-movie-service test
```
预期：PASS，4 个测试全绿。

- [x] **步骤 9：启动并冒烟**

```bash
cd /c/java/workspace/AICoding/ticket_cloud/ticket-movie-service && mvn spring-boot:run
```
预期：`Tomcat started on port 8082`。

```bash
curl -s http://127.0.0.1:8082/api/movie/list
```
预期：4 部影片，中文正常。

```bash
curl -s "http://127.0.0.1:8082/api/schedule/list?movieId=1"
```
预期：场次 1、2（星际穿越的两场）。

```bash
curl -s http://127.0.0.1:8082/api/schedule/1
```
预期：`movieTitle: 星际穿越`、`cinemaName: 万达影城（中关村店）`、`price: 45.00`

```bash
curl -s http://127.0.0.1:8082/api/schedule/999
```
预期：`{"code":404,"message":"场次不存在","data":null}`

- [ ] ~~**步骤 10：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-movie-service/
git commit -m "feat(movie): add read-only movie and schedule service"
```

---

## 任务 4：seat-service（座位图与选座锁座）

**文件：**
- 创建：`ticket-seat-service/pom.xml`
- 创建：`.../SeatServiceApplication.java`
- 创建：`.../config/MybatisPlusConfig.java`
- 创建：`.../config/SeatLockProperties.java`
- 创建：`.../entity/Seat.java`
- 创建：`.../mapper/SeatMapper.java`
- 创建：`.../dto/{SeatView,SeatMapResponse,LockSeatRequest}.java`
- 创建：`.../service/SeatMapService.java`
- 创建：`.../service/SeatLockService.java` ← **本计划最核心的类**
- 创建：`.../controller/SeatController.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/seat/service/SeatLockServiceTest.java`

### 锁座的一致性设计（先读这段，再写代码）

**占位用 `RBucket.trySet`，不用分布式锁。** `trySet(value, ttl, unit)` 对应 Redis 的 `SET key value NX PX ttl`，本身就是原子操作。48 个座位各占一个 key，谁抢到算谁的。**加锁反而是错的**——锁会把并发变成串行，而且多了一个「锁没释放」的故障模式。

顺序是 **先占 Redis、再写库**，不是反过来：

```
① Redis trySet 全部座位  ──失败──> 回滚已占的 → 抛「座位已被占用」
        │ 成功
② DB 条件 UPDATE（status=0）
        │
        ├─ 影响行数 == 座位数  → 完成
        └─ 影响行数 <  座位数  → 回滚 Redis 占位 → 抛「座位已售出」
```

**为什么 Redis 在前**：Redis 是廉价的快速失败闸门。绝大多数并发冲突在这一步就被挡掉了，不会打到数据库。如果反过来（先写库再占 Redis），每个冲突请求都要开一次数据库事务。

**两处必须回滚**：Redis 占位成功后，任何后续失败都必须把已占的 key 删掉，否则会留下"幽灵占位"——数据库里座位是可售的，但 Redis 说被人占了，**这个座位直到 TTL 到期前谁都买不了**。

**幂等**：同一订单重复锁同一批座位不能报错（Feign 重试、用户重复点击都会触发）。做法是占位前先 `get()` 看一眼，如果值已经是本订单的 orderNo 就跳过。数据库那边用 `OR order_no = #{orderNo}` 让重试也能命中同一批行。

- [x] **步骤 1：加进父 POM 的 modules**

```xml
    <module>ticket-seat-service</module>
```

- [x] **步骤 2：编写 pom.xml**

`pom.xml` 与 `ticket-user-service` 的基本一致，**去掉 jjwt 与 spring-security-crypto**，**加上 Redisson**：

```xml
    <dependency>
      <groupId>org.redisson</groupId>
      <artifactId>redisson-spring-boot-starter</artifactId>
    </dependency>
```

**版本由父 POM 管理，这里不要写 `<version>`**。父 POM 里锁的是 3.52.0——它携带 `redisson-spring-data-35`，对位 Boot 3.5。装成 4.x 会导致 `RedisConnectionFactory` 自动装配失败。

另外**不要**再单独引入 `spring-boot-starter-data-redis`——`redisson-spring-boot-starter` 已经带进来了，且已经排除了 Lettuce 和 Jedis。

- [x] **步骤 3：编写启动类与配置**

创建 `.../SeatServiceApplication.java`：

```java
package com.ticketcloud.seat;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * ConfigurationPropertiesScan 在这里【不能省】——
 * SeatLockProperties 只有 @ConfigurationProperties、没有 @Component，
 * 不扫描它就不会被注册成 bean，SeatLockService 的构造器注入会在启动时
 * 报 "no qualifying bean of type 'SeatLockProperties'"。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.seat.config")
@MapperScan("com.ticketcloud.seat.mapper")
public class SeatServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(SeatServiceApplication.class, args);
    }
}
```

创建 `.../config/MybatisPlusConfig.java`：与 user-service 相同，package 换成 `com.ticketcloud.seat.config`。

创建 `.../config/SeatLockProperties.java`：

```java
package com.ticketcloud.seat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ticket.seat")
public class SeatLockProperties {

    /** 座位占位存活时长（分钟）。到期自动释放，不需要额外的清理任务。 */
    private long lockTtlMinutes = 15;

    public long getLockTtlMinutes() { return lockTtlMinutes; }
    public void setLockTtlMinutes(long lockTtlMinutes) { this.lockTtlMinutes = lockTtlMinutes; }
}
```

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8083

spring:
  application:
    name: ticket-seat-service
  datasource:
    url: jdbc:mysql://127.0.0.1:3307/ticket_seat?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    username: ticket
    password: ticket123
    driver-class-name: com.mysql.cj.jdbc.Driver
  # redisson-spring-boot-starter 读的是 spring.data.redis.* 前缀（Boot 2.4+ 起），
  # 不是旧的 spring.redis.*。写错了它会用默认的 localhost:6379，
  # 恰好本机就是 6379，所以连错了也看不出来 —— 端口一改才会暴露。
  data:
    redis:
      host: 127.0.0.1
      port: 6379
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto

ticket:
  seat:
    lock-ttl-minutes: 15
```

- [x] **步骤 4：编写实体、Mapper 与 DTO**

创建 `.../entity/Seat.java`：

```java
package com.ticketcloud.seat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("seat")
public class Seat {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long scheduleId;
    private Integer rowNo;
    private Integer colNo;
    private Integer seatType;
    /** 0 可售 / 1 已锁 / 2 已售 */
    private Integer status;
    private String orderNo;
    /** 审计用的占位时间；释放由 Redis TTL 驱动，不由本字段驱动 */
    private LocalDateTime lockExpireAt;
    private Integer version;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Integer getRowNo() { return rowNo; }
    public void setRowNo(Integer rowNo) { this.rowNo = rowNo; }
    public Integer getColNo() { return colNo; }
    public void setColNo(Integer colNo) { this.colNo = colNo; }
    public Integer getSeatType() { return seatType; }
    public void setSeatType(Integer seatType) { this.seatType = seatType; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public LocalDateTime getLockExpireAt() { return lockExpireAt; }
    public void setLockExpireAt(LocalDateTime lockExpireAt) { this.lockExpireAt = lockExpireAt; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
}
```

创建 `.../mapper/SeatMapper.java`：

```java
package com.ticketcloud.seat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.seat.entity.Seat;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeatMapper extends BaseMapper<Seat> {

    /**
     * 把座位置为「已锁」。
     *
     * WHERE 里 status = 0 是原子性的检查，影响行数就是「真正抢到几个座位」。
     * OR order_no = #{orderNo} 是为了幂等 —— 同一订单重试时，那些行已经是
     * 本订单锁的（status 已经是 1），没有这个条件重试会匹配 0 行，被误判成
     * 「座位被抢」。
     */
    @Update("""
            <script>
            UPDATE seat SET status = 1, order_no = #{orderNo}, lock_expire_at = #{expireAt}
            WHERE schedule_id = #{scheduleId}
              AND (status = 0 OR order_no = #{orderNo})
              AND id IN
              <foreach collection='seatIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int lockSeats(@Param("scheduleId") Long scheduleId,
                  @Param("seatIds") List<Long> seatIds,
                  @Param("orderNo") String orderNo,
                  @Param("expireAt") LocalDateTime expireAt);

    /**
     * 释放座位，退回可售。
     *
     * 条件里带 order_no = #{orderNo} 是防止【误释放别人的座位】——
     * 没有这个条件，一个错误的 orderNo 就能把别人锁着的座位放掉。
     */
    @Update("""
            <script>
            UPDATE seat SET status = 0, order_no = NULL, lock_expire_at = NULL
            WHERE schedule_id = #{scheduleId}
              AND order_no = #{orderNo}
              AND status = 1
              AND id IN
              <foreach collection='seatIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int releaseSeats(@Param("scheduleId") Long scheduleId,
                     @Param("seatIds") List<Long> seatIds,
                     @Param("orderNo") String orderNo);
}
```

**注意 `lockSeats` 用的是 Java 文本块 `"""`**——`@Update` 里的 `<script>` 标签必须整体作为字符串传给 MyBatis，用普通字符串拼接会把 `<foreach>` 写得很容易漏空格。

创建 `.../dto/SeatView.java`：

```java
package com.ticketcloud.seat.dto;

public class SeatView {

    private Long seatId;
    private Integer rowNo;
    private Integer colNo;
    /** 0 可售 / 1 已锁 / 2 已售 */
    private Integer status;

    public SeatView() {}

    public SeatView(Long seatId, Integer rowNo, Integer colNo, Integer status) {
        this.seatId = seatId;
        this.rowNo = rowNo;
        this.colNo = colNo;
        this.status = status;
    }

    public Long getSeatId() { return seatId; }
    public void setSeatId(Long seatId) { this.seatId = seatId; }
    public Integer getRowNo() { return rowNo; }
    public void setRowNo(Integer rowNo) { this.rowNo = rowNo; }
    public Integer getColNo() { return colNo; }
    public void setColNo(Integer colNo) { this.colNo = colNo; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
```

创建 `.../dto/SeatMapResponse.java`：

```java
package com.ticketcloud.seat.dto;

import java.util.List;

public class SeatMapResponse {

    private Long scheduleId;
    private int rows;
    private int cols;
    private List<SeatView> seats;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public int getRows() { return rows; }
    public void setRows(int rows) { this.rows = rows; }
    public int getCols() { return cols; }
    public void setCols(int cols) { this.cols = cols; }
    public List<SeatView> getSeats() { return seats; }
    public void setSeats(List<SeatView> seats) { this.seats = seats; }
}
```

创建 `.../dto/LockSeatRequest.java`：

```java
package com.ticketcloud.seat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public class LockSeatRequest {

    @NotNull(message = "场次不能为空")
    private Long scheduleId;

    @NotEmpty(message = "至少选择一个座位")
    private List<Long> seatIds;

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public List<Long> getSeatIds() { return seatIds; }
    public void setSeatIds(List<Long> seatIds) { this.seatIds = seatIds; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
}
```

- [x] **步骤 5：编写失败的测试**

创建 `ticket-seat-service/src/test/java/com/ticketcloud/seat/service/SeatLockServiceTest.java`：

```java
package com.ticketcloud.seat.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 不连 Redis、不连库 —— RedissonClient / RBucket / SeatMapper 全部 mock。
 *
 * 注意 bucket 的 mock 是【有状态的】：trySet 成功会改变 get 的返回值，
 * delete 会清空。这不是过度设计 —— SeatLockService 的「删前核对 value」
 * 这个安全检查，只有 mock 具备真实 Redis 的读写语义才测得到。
 * 用无状态的 thenReturn 写，那个检查永远是空跑。
 */
class SeatLockServiceTest {

    private RedissonClient redisson;
    private SeatMapper seatMapper;
    private SeatLockService seatLockService;

    private static final Long SCHEDULE = 1L;
    private static final String ORDER = "20261101120000ABCD";

    @BeforeEach
    void setUp() {
        redisson = mock(RedissonClient.class);
        seatMapper = mock(SeatMapper.class);

        SeatLockProperties props = new SeatLockProperties();
        props.setLockTtlMinutes(15);

        seatLockService = new SeatLockService(redisson, seatMapper, props);
    }

    /**
     * 一个有状态的 bucket，模拟 Redis 的 SET NX PX 语义：
     * 只有当前为空时 trySet 才成功；成功后 get 返回写入的值；delete 清空。
     */
    private RBucket<String> fakeBucket(String initialValue) {
        AtomicReference<String> value = new AtomicReference<>(initialValue);
        @SuppressWarnings("unchecked")
        RBucket<String> b = mock(RBucket.class);

        when(b.get()).thenAnswer(inv -> value.get());
        when(b.trySet(anyString(), anyLong(), any(TimeUnit.class)))
                .thenAnswer(inv -> value.compareAndSet(null, inv.getArgument(0)));
        when(b.delete()).thenAnswer(inv -> {
            boolean had = value.get() != null;
            value.set(null);
            return had;
        });
        return b;
    }

    @Test
    void lock_succeeds_when_all_seats_are_free() {
        // 注意：fakeBucket 必须在 when(...) 【外面】先建好。
        // 写成 when(...).thenReturn(fakeBucket(null)) 会抛 UnfinishedStubbingException ——
        // fakeBucket 内部在 stub 另一个 mock，而外层的 when 还没结束。
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket(null);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(2);

        assertDoesNotThrow(() -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));
        verify(seatMapper).lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any());
    }

    @Test
    void lock_rolls_back_already_acquired_seats_when_one_is_taken() {
        // 第一个座位抢到，第二个被别人占了 —— 必须把第一个释放掉
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket("SOMEONE_ELSE");
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);

        BusinessException e = assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));
        assertTrue(e.getMessage().contains("已被占用"));

        // 关键断言：已占的那个必须被清掉，否则座位会被幽灵占住
        assertNull(b1.get(), "101 的占位应该已被回滚");
        // 而且绝不能去写库
        verify(seatMapper, never()).lockSeats(any(), anyList(), anyString(), any());
    }

    @Test
    void lock_rolls_back_redis_when_db_update_affected_fewer_rows() {
        // Redis 占位都成功，但数据库只有 1 个座位真的可售（另一个已售出）
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket(null);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(1);

        assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));

        assertNull(b1.get(), "101 的占位应该已被回滚");
        assertNull(b2.get(), "102 的占位应该已被回滚");
    }

    @Test
    void lock_is_idempotent_for_the_same_order() {
        // 两个座位都已经是本订单占的 —— 应跳过 trySet，不报错，值保持不变
        RBucket<String> b1 = fakeBucket(ORDER);
        RBucket<String> b2 = fakeBucket(ORDER);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(2);

        assertDoesNotThrow(() -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));

        verify(b1, never()).trySet(anyString(), anyLong(), any());
        verify(b2, never()).trySet(anyString(), anyLong(), any());
        assertEquals(ORDER, b1.get(), "幂等调用不应把占位弄丢");
    }

    @Test
    void release_deletes_redis_keys_and_updates_db() {
        RBucket<String> b1 = fakeBucket(ORDER);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(seatMapper.releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER))).thenReturn(1);

        seatLockService.release(SCHEDULE, List.of(101L), ORDER);

        assertNull(b1.get());
        verify(seatMapper).releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER));
    }

    @Test
    void release_does_not_delete_a_key_held_by_another_order() {
        // 该座位的 Redis 占位已经属于别人（比如本订单 TTL 到期后被别人抢走）
        RBucket<String> b1 = fakeBucket("SOMEONE_ELSE");
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(seatMapper.releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER))).thenReturn(0);

        seatLockService.release(SCHEDULE, List.of(101L), ORDER);

        // 删别人的占位 = 把别人正在买的座位弄没了
        assertEquals("SOMEONE_ELSE", b1.get(), "不该动别人的占位");
        verify(b1, never()).delete();
    }

    @Test
    void lock_rejects_empty_seat_list() {
        assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(), ORDER));
        verifyNoInteractions(redisson);
    }
}
```

- [x] **步骤 6：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-seat-service test -Dtest=SeatLockServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 SeatLockService」。

- [x] **步骤 7：编写 SeatLockService**

创建 `.../service/SeatLockService.java`：

```java
package com.ticketcloud.seat.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 选座占位。全项目并发正确性最关键的一个类。
 *
 * 核心不变量：**Redis 占位与数据库状态必须同进同退**。
 * 任何一步失败都要把已经发生的那一半撤回来，否则会留下幽灵占位
 * （库里可售、Redis 说被占），那个座位在 TTL 到期前谁都买不了。
 */
@Service
public class SeatLockService {

    private static final String KEY_PREFIX = "seat:occupy:";

    private final RedissonClient redisson;
    private final SeatMapper seatMapper;
    private final SeatLockProperties props;

    public SeatLockService(RedissonClient redisson, SeatMapper seatMapper, SeatLockProperties props) {
        this.redisson = redisson;
        this.seatMapper = seatMapper;
        this.props = props;
    }

    /**
     * 锁座。幂等：同一 orderNo 重复调用不会报错，也不会重复占位。
     */
    public void lock(Long scheduleId, List<Long> seatIds, String orderNo) {
        if (seatIds == null || seatIds.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "至少选择一个座位");
        }

        List<Long> acquired = new ArrayList<>(seatIds.size());

        // ① 逐个抢 Redis 占位。抢不到就把已抢到的放掉。
        for (Long seatId : seatIds) {
            RBucket<String> bucket = bucket(scheduleId, seatId);

            // 幂等：已经是本订单占的，跳过
            if (orderNo.equals(bucket.get())) {
                continue;
            }

            boolean ok = bucket.trySet(orderNo, props.getLockTtlMinutes(), TimeUnit.MINUTES);
            if (!ok) {
                rollbackRedis(scheduleId, acquired, orderNo);
                throw new BusinessException(ResultCode.SEAT_OCCUPIED, "座位已被占用，请重新选择");
            }
            acquired.add(seatId);
        }

        // ② 落库。影响行数必须等于座位数 —— 少了说明有座位已经售出，
        //    Redis 那边是空窗期（占位被 TTL 清掉了但库里仍是已售）。
        int rows = seatMapper.lockSeats(
                scheduleId, seatIds, orderNo,
                LocalDateTime.now().plusMinutes(props.getLockTtlMinutes()));

        if (rows < seatIds.size()) {
            rollbackRedis(scheduleId, acquired, orderNo);
            throw new BusinessException(ResultCode.SEAT_OCCUPIED, "座位已售出，请重新选择");
        }
    }

    /**
     * 释放占位。订单取消、超时关单时调用。
     *
     * 不抛异常：释放失败是个「漏网之鱼」问题（座位多占一会儿），
     * 抛异常会让调用方以为整个关单流程失败了，而实际上订单状态已经是
     * CANCELLED —— 那种不一致比多占一会儿座位严重得多。
     */
    public void release(Long scheduleId, List<Long> seatIds, String orderNo) {
        if (seatIds == null || seatIds.isEmpty()) {
            return;
        }
        rollbackRedis(scheduleId, seatIds, orderNo);
        seatMapper.releaseSeats(scheduleId, seatIds, orderNo);
    }

    /**
     * 把一批座位在 Redis 上的占位撤掉。
     *
     * 删之前必须核对 value 仍是本订单 —— 直接 delete 是危险的：
     * 如果本订单的 TTL 已经到期、座位被另一个订单抢走了，无脑 delete
     * 会把别人正在付款的座位弄没。
     */
    private void rollbackRedis(Long scheduleId, List<Long> seatIds, String orderNo) {
        for (Long seatId : seatIds) {
            RBucket<String> bucket = bucket(scheduleId, seatId);
            if (orderNo.equals(bucket.get())) {
                bucket.delete();
            }
        }
    }

    private RBucket<String> bucket(Long scheduleId, Long seatId) {
        return redisson.getBucket(KEY_PREFIX + scheduleId + ":" + seatId);
    }
}
```

创建 `.../service/SeatMapService.java`：

```java
package com.ticketcloud.seat.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.dto.SeatMapResponse;
import com.ticketcloud.seat.dto.SeatView;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SeatMapService {

    private final SeatMapper seatMapper;

    public SeatMapService(SeatMapper seatMapper) {
        this.seatMapper = seatMapper;
    }

    /**
     * 座位图。纯读，直接查库 —— 48 行数据不值得为它加一层缓存，
     * 而缓存会引入「缓存与库不一致」这个新的故障模式。
     * 热点问题由计划 4 的 Sentinel 限流解决，不是靠缓存。
     */
    public SeatMapResponse getMap(Long scheduleId) {
        List<Seat> seats = seatMapper.selectList(
                Wrappers.<Seat>lambdaQuery()
                        .eq(Seat::getScheduleId, scheduleId)
                        .orderByAsc(Seat::getRowNo)
                        .orderByAsc(Seat::getColNo));

        if (seats.isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在或未开放选座");
        }

        int rows = seats.stream().mapToInt(Seat::getRowNo).max().orElse(0);
        int cols = seats.stream().mapToInt(Seat::getColNo).max().orElse(0);

        SeatMapResponse resp = new SeatMapResponse();
        resp.setScheduleId(scheduleId);
        resp.setRows(rows);
        resp.setCols(cols);
        resp.setSeats(seats.stream()
                .map(s -> new SeatView(s.getId(), s.getRowNo(), s.getColNo(), s.getStatus()))
                .toList());
        return resp;
    }
}
```

创建 `.../controller/SeatController.java`：

```java
package com.ticketcloud.seat.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.seat.dto.LockSeatRequest;
import com.ticketcloud.seat.dto.SeatMapResponse;
import com.ticketcloud.seat.service.SeatLockService;
import com.ticketcloud.seat.service.SeatMapService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 面向用户的座位图查询 + 面向内部服务的锁座/释放。
 *
 * 三者都在 /api/seat 下，但计划 3 配网关时只会放行 GET /api/seat/map/**，
 * 其余留给内网 —— 路径即边界，不靠请求头判断调用方是谁。
 */
@RestController
@RequestMapping("/api/seat")
public class SeatController {

    private final SeatMapService seatMapService;
    private final SeatLockService seatLockService;

    public SeatController(SeatMapService seatMapService, SeatLockService seatLockService) {
        this.seatMapService = seatMapService;
        this.seatLockService = seatLockService;
    }

    @GetMapping("/map/{scheduleId}")
    public Result<SeatMapResponse> map(@PathVariable Long scheduleId) {
        return Result.success(seatMapService.getMap(scheduleId));
    }

    @PostMapping("/lock")
    public Result<Void> lock(@Valid @RequestBody LockSeatRequest req) {
        seatLockService.lock(req.getScheduleId(), req.getSeatIds(), req.getOrderNo());
        return Result.success();
    }

    @PostMapping("/release")
    public Result<Void> release(@Valid @RequestBody LockSeatRequest req) {
        seatLockService.release(req.getScheduleId(), req.getSeatIds(), req.getOrderNo());
        return Result.success();
    }
}
```

- [x] **步骤 8：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-seat-service test
```
预期：PASS，7 个测试全绿。

- [x] **步骤 9：启动并冒烟**

```bash
cd /c/java/workspace/AICoding/ticket_cloud/ticket-seat-service && mvn spring-boot:run
```
预期：`Tomcat started on port 8083`。

```bash
# 场次 1 的座位图（48 个座位，全部可售）
curl -s http://127.0.0.1:8083/api/seat/map/1 | head -c 300
```
预期：`{"code":200,...,"data":{"scheduleId":1,"rows":6,"cols":8,"seats":[...]}}`

```bash
# 锁两个座位
curl -s -X POST http://127.0.0.1:8083/api/seat/lock \
  -H "Content-Type: application/json" \
  -d '{"scheduleId":1,"seatIds":[1,2],"orderNo":"TESTORDER0001"}'
```
预期：`{"code":200,"message":"操作成功","data":null}`

```bash
# 再查座位图 —— 前两个应变 1（已锁）
curl -s http://127.0.0.1:8083/api/seat/map/1 | grep -o '"seatId":1,"rowNo":[0-9]*,"colNo":[0-9]*,"status":[0-9]*'
```
预期：`"status":1`

```bash
# 验证 Redis 里的占位（应该有两个 key，且带 TTL）
docker exec tc-redis redis-cli --scan --pattern "seat:occupy:1:*"
docker exec tc-redis redis-cli ttl "seat:occupy:1:1"
```
预期：列出两个 key；TTL 是 900 左右（15 分钟）

```bash
# 换一个订单抢同样的座位 —— 必须失败
curl -s -X POST http://127.0.0.1:8083/api/seat/lock \
  -H "Content-Type: application/json" \
  -d '{"scheduleId":1,"seatIds":[1,3],"orderNo":"TESTORDER0002"}'
```
预期：`{"code":409,"message":"座位已被占用，请重新选择","data":null}`
**并且座位 3 不能被占住**（Redis 里不该出现 `seat:occupy:1:3`）——这正是回滚逻辑在起作用：
```bash
docker exec tc-redis redis-cli exists "seat:occupy:1:3"
```
预期：`0`

```bash
# 释放
curl -s -X POST http://127.0.0.1:8083/api/seat/release \
  -H "Content-Type: application/json" \
  -d '{"scheduleId":1,"seatIds":[1,2],"orderNo":"TESTORDER0001"}'
docker exec tc-redis redis-cli exists "seat:occupy:1:1"
```
预期：`0`（占位已删，座位回到可售）

- [ ] ~~**步骤 10：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-seat-service/
git commit -m "feat(seat): add seat map query and Redis-based seat locking"
```

---

## 实施记录

### 2026-10-16 三个服务全部完成

| 服务 | 单测 | 冒烟 |
|---|---|---|
| ticket-user-service | 21（JwtUtil 5 + AuthService 9 + AccountService 7） | 6 项全通过 |
| ticket-movie-service | 4 | 4 项全通过 |
| ticket-seat-service | 7 | 7 项全通过 |
| **合计** | **32** | — |

### 执行中踩到并已修回的 5 个坑

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | Nacos 注册的 IP 是 `192.168.168.1` | 本机 7 个网卡，Nacos 自动网卡选择挑中了 VMware VMnet8 | 每个服务的 `application.yml` 显式写 `spring.cloud.nacos.discovery.ip: 127.0.0.1`。**已写进「跨服务约定」** |
| 2 | 测试编译不过：`thenReturn(RBucket<String>)` 找不到合适的方法 | `RedissonClient.getBucket` 是泛型方法 `<V> RBucket<V> getBucket(String)`，Mockito 推断不出 `V` | 加类型见证：`redisson.<String>getBucket(...)` |
| 3 | `rollbackRedis` 的「删前核对 value」检查测不到 | 原测试用无状态 mock，`trySet` 成功后 `get()` 仍返回 null。而真实 Redis 里 `SET NX` 成功后 `GET` 必然返回刚写入的值 | 把 bucket mock 改成**有状态**的（`AtomicReference` 模拟真实读写语义）。**无状态 mock 会让这个安全检查永远空跑** |
| 4 | `UnfinishedStubbingException` | 写成 `when(...).thenReturn(fakeBucket(null))`——`fakeBucket` 内部在 stub 另一个 mock，而外层 `when` 还没结束 | 先建对象、再 stub：`RBucket b1 = fakeBucket(null); when(...).thenReturn(b1);` |
| 5 | 响应体里多了个 `"success":true` | `Result.isSuccess()` 是 `is` 前缀的 getter，Jackson 把它当属性序列化了 | 无害且方便，**保留**。但这是计划 1 没定义的契约，计划 3 的网关解析响应时要按这个格式 |

### 实证出来的行为（不是推断）

```
锁座成功      Redis 出现 seat:occupy:1:1 / :2，TTL=899（15 分钟）；库里 status=1, order_no 落上
抢已占座位    409「座位已被占用」；且【空闲的那个座位没有被幽灵占住】—— Redis 无 key、库里 status 仍为 0
同订单重锁    200（幂等，不报错、不丢占位）
释放          Redis key 清零，库里 status 回 0、order_no 置 NULL
金额守恒      1000 → 冻结 88 → 912/88 → 解冻 → 1000
```

### 与计划的出入

**单测数量**：计划写 31 个，实际 32 个（AuthServiceTest 多了一个 `register_defaults_nickname_to_username_when_absent`）。

---

## 本计划的完成标志

- [x] `mvn clean install` 全绿 —— BUILD SUCCESS
- [x] user / movie / seat 三个服务都能独立启动并注册到 Nacos —— 三者均在服务列表里，注册 IP 均为 127.0.0.1
- [x] 单测总数 **32 个**（JwtUtil 5 + AuthService 9 + AccountService 7 + ScheduleService 4 + SeatLockService 7）
- [x] `POST /api/user/login` 用种子账号 `alice/123456` 能拿到 token
- [x] `GET /api/schedule/1` 返回的 `movieTitle` 是「星际穿越」
- [x] `POST /api/seat/lock` 成功后，Redis 里出现带 TTL(899s) 的占位 key，数据库 `seat.status` 变 1
- [x] **抢同一个座位会失败，且失败时 Redis 里不留下任何占位** —— 订单 0002 抢 [空闲座3, 已占座1] 返回 409，座3 的 Redis key 不存在、库里 status 仍为 0
- [x] `POST /api/seat/release` 后 Redis key 消失、`seat.status` 回到 0

**注意：单测总数 32 而不是计划里写的 31** —— AuthServiceTest 多写了一个「昵称为空时回退到用户名」的用例。加上 ticket-common 的 8 个，全项目当前共 **40 个单测**。

**执行完成后，三个服务仍在本机运行**（8081 / 8082 / 8083）。不用时按端口找 PID 停掉：
```bash
netstat -ano | grep LISTENING | grep -E ":808[123]"
taskkill //F //PID <pid>
```
**不要用 `taskkill //F //IM java.exe`** —— 那会杀掉机器上所有 Java 进程，包括 Maven 守护进程和你别的项目。

## 下一步

计划 3：order / payment / notification / gateway。届时会用到本计划暴露的内部接口：
- `/api/account/freeze`、`/api/account/deduct`、`/api/account/unfreeze`
- `/api/seat/lock`、`/api/seat/release`
- `/api/schedule/{id}`（下单时校验票价）
