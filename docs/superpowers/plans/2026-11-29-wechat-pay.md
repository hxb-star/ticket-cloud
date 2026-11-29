# 微信支付（Native 扫码）接入实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。
>
> **本项目提交规则：** 用户要求不得自动 `git commit` / `git push`。每个任务末尾的提交步骤必须先展示 `git diff --stat` 摘要并等待用户确认，确认后才执行。

**目标：** 在 ticket-payment-service 中按微信支付 APIv3 协议实现 Native 扫码支付，包含 mock/real 双模式、回调验签解密、主动查单和超时关单同步。

**架构：** 手写 APIv3 签名/验签/加解密与 HTTP 客户端；mock 模式在服务内嵌实现相同 `/v3` 协议的模拟网关，客户端通过 HTTP 访问，因此两种模式共用同一条代码路径。支付成功仍通过现有 `ticket.payment.succeeded` Kafka 事件驱动订单结算。

**技术栈：** Java 17、Spring Boot 3.5.16、RestClient、MyBatis-Plus、Kafka、JUnit 5 + Mockito、Vue 3 + qrcode。

---

## 文件结构

| 文件 | 职责 |
|---|---|
| `ticket-payment-service/.../entity/Payment.java` | 支付流水，新增预支付/交易状态字段 |
| `ticket-payment-service/.../dto/OrderView.java` | 增加 `expireAt` |
| `ticket-payment-service/.../wechat/WechatPayProperties.java` | 微信支付配置 |
| `ticket-payment-service/.../wechat/WechatPayCrypto.java` | RSA 签名/验签、AES-256-GCM、PEM 读写 |
| `ticket-payment-service/.../wechat/WechatPaySigner.java` | APIv3 请求/响应头签名与校验 |
| `ticket-payment-service/.../wechat/WechatKeyManager.java` | 商户/平台密钥加载，mock 模式自动生成 |
| `ticket-payment-service/.../wechat/WechatPayHttpClient.java` | 带签名的 HTTP 传输与应答验签 |
| `ticket-payment-service/.../wechat/WechatPayClient.java` | 下单/查单/关单业务封装 |
| `ticket-payment-service/.../wechat/WechatPayCallbackVerifier.java` | 回调验签与解密 |
| `ticket-payment-service/.../wechat/WechatPayException.java` | 微信协议异常（含 HTTP 状态与错误码） |
| `ticket-payment-service/.../wechat/WechatAmounts.java` | 元转分 |
| `ticket-payment-service/.../wechat/mock/MockWechatPayController.java` | 模拟微信 `/v3` 网关 |
| `ticket-payment-service/.../wechat/mock/MockPayService.java` | 模拟用户扫码支付 |
| `ticket-payment-service/.../wechat/mock/MockWechatPayNotifier.java` | 生成并投递加密签名回调 |
| `ticket-payment-service/.../wechat/mock/MockPayController.java` | `POST /api/payment/mock/{paymentNo}/pay` |
| `ticket-payment-service/.../dto/wechat/*.java` | APIv3 请求/响应 DTO |
| `ticket-payment-service/.../dto/PrepayResponse.java` | prepay 接口响应 |
| `ticket-payment-service/.../dto/PaymentStatusResponse.java` | 支付单状态响应 |
| `ticket-payment-service/.../service/PaymentService.java` | 支付单生命周期（prepay/查询/关单/查单候选） |
| `ticket-payment-service/.../service/PaymentSettlementService.java` | 回调与查单共用的结算逻辑 |
| `ticket-payment-service/.../service/PaymentReconcileJob.java` | 定时主动查单 |
| `ticket-payment-service/.../consumer/OrderCancelledConsumer.java` | 订单取消时关闭微信支付单 |
| `ticket-payment-service/.../controller/PaymentController.java` | prepay / 状态查询 |
| `ticket-payment-service/.../controller/PaymentNotifyController.java` | 微信回调入口 |
| `ticket-payment-service/.../config/KafkaConsumerConfig.java` | 消费者重试 + DLT |
| `ticket-payment-service/.../config/KafkaTopicConfig.java` | 新增 order.cancelled DLT topic |
| `ticket-gateway/.../filter/JwtAuthFilter.java` | 放行回调路径 |
| `docker/init-sql/06-ticket-payment.sql` | 建表脚本同步 |
| `docker/init-sql/09-wechat-payment-migration.sql` | 已有库迁移 |
| `scripts/smoke-test.sh` | 冒烟改为 prepay + mock pay |
| `frontend/src/api/payment.ts` | 新支付 API |
| `frontend/src/types/api.ts` | 新支付类型 |
| `frontend/src/views/order/PaymentView.vue` | 二维码支付交互 |

---

## 任务 1：支付单据数据模型与数据库迁移

**文件：**
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/entity/Payment.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/OrderView.java`
- 修改：`docker/init-sql/06-ticket-payment.sql`
- 创建：`docker/init-sql/09-wechat-payment-migration.sql`

- [ ] **步骤 1：给 Payment 实体增加字段**

在 `paidAt` 之后加入：

```java
    /** 微信预支付交易会话标识（Native 模式可能为空） */
    private String prepayId;
    /** Native 支付二维码链接 */
    private String codeUrl;
    /** 微信交易状态：NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR */
    private String tradeState;
    /** 微信支付交易号 */
    private String transactionId;
    /** 支付成功事件是否已成功发送 */
    private Boolean eventPublished;
    /** 更新时间 */
    private LocalDateTime updatedAt;
```

在类末尾补齐 getter/setter：

```java
    public String getPrepayId() { return prepayId; }
    public void setPrepayId(String prepayId) { this.prepayId = prepayId; }
    public String getCodeUrl() { return codeUrl; }
    public void setCodeUrl(String codeUrl) { this.codeUrl = codeUrl; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }
    public Boolean getEventPublished() { return eventPublished; }
    public void setEventPublished(Boolean eventPublished) { this.eventPublished = eventPublished; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
```

- [ ] **步骤 2：给 OrderView 增加过期时间**

在 `ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/OrderView.java` 中加入：

```java
import java.time.LocalDateTime;
```

字段与访问器：

```java
    private LocalDateTime expireAt;

    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
```

- [ ] **步骤 3：更新建表脚本**

把 `docker/init-sql/06-ticket-payment.sql` 的 `payment` 表改为：

```sql
CREATE TABLE IF NOT EXISTS payment (
  id              BIGINT PRIMARY KEY AUTO_INCREMENT,
  payment_no      VARCHAR(32) NOT NULL,
  order_no        VARCHAR(32) NOT NULL,
  user_id         BIGINT NOT NULL,
  amount          DECIMAL(10,2) NOT NULL,
  channel         VARCHAR(24) COMMENT 'ALIPAY/WECHAT/MOCK',
  status          VARCHAR(16) NOT NULL COMMENT 'INIT/SUCCESS/FAILED/CLOSED',
  paid_at         DATETIME,
  prepay_id       VARCHAR(64),
  code_url        VARCHAR(512),
  trade_state     VARCHAR(32) COMMENT 'NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR',
  transaction_id  VARCHAR(64),
  event_published TINYINT(1) NOT NULL DEFAULT 0,
  updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  active_order_no VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED,
  created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_payment_no (payment_no),
  UNIQUE KEY uk_active_order (active_order_no),
  KEY idx_order_no (order_no),
  KEY idx_order_status (order_no, status),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付流水';

-- payment 不参与 Seata 全局事务（支付是外部渠道回调驱动的异步环节），因此【没有】undo_log 表。
```

- [ ] **步骤 4：新增可重复执行的迁移脚本**

创建 `docker/init-sql/09-wechat-payment-migration.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_payment;

DROP PROCEDURE IF EXISTS add_wechat_payment_columns;
DELIMITER $$
CREATE PROCEDURE add_wechat_payment_columns()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'prepay_id'
  ) THEN
    ALTER TABLE payment
      ADD COLUMN prepay_id VARCHAR(64) NULL AFTER paid_at,
      ADD COLUMN code_url VARCHAR(512) NULL AFTER prepay_id,
      ADD COLUMN trade_state VARCHAR(32) NULL AFTER code_url,
      ADD COLUMN transaction_id VARCHAR(64) NULL AFTER trade_state,
      ADD COLUMN event_published TINYINT(1) NOT NULL DEFAULT 0 AFTER transaction_id,
      ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER event_published,
      ADD COLUMN active_order_no VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED AFTER updated_at;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'uk_active_order'
  ) THEN
    ALTER TABLE payment
      ADD UNIQUE KEY uk_active_order (active_order_no),
      ADD KEY idx_order_status (order_no, status),
      ADD KEY idx_status_created (status, created_at);
  END IF;
END$$
DELIMITER ;

CALL add_wechat_payment_columns();
DROP PROCEDURE add_wechat_payment_columns;
```

- [ ] **步骤 5：在本地库执行迁移并验证**

运行：

```bash
docker exec -i tc-mysql mysql -uroot -proot ticket_payment < docker/init-sql/09-wechat-payment-migration.sql
docker exec -i tc-mysql mysql -uroot -proot -e "DESC ticket_payment.payment; SHOW INDEX FROM ticket_payment.payment;"
```

预期：能看到 `prepay_id`、`code_url`、`trade_state`、`transaction_id`、`event_published`、`updated_at`、`active_order_no`，以及 `uk_active_order`、`idx_order_status`、`idx_status_created`。

- [ ] **步骤 6：编译验证**

运行：`mvn -pl ticket-payment-service -am -q -DskipTests compile`

预期：BUILD SUCCESS。

- [ ] **步骤 7：提交检查点**

运行 `git diff --stat`，向用户展示摘要并等待确认后 commit：

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/entity/Payment.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/OrderView.java \
        docker/init-sql/06-ticket-payment.sql \
        docker/init-sql/09-wechat-payment-migration.sql
git commit -m "feat: extend payment model for wechat pay"
```

---

## 任务 2：微信支付配置与启动装配

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayProperties.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/PaymentServiceApplication.java`
- 修改：`ticket-payment-service/src/main/resources/application.yml`

- [ ] **步骤 1：创建配置类**

```java
package com.ticketcloud.payment.wechat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

@RefreshScope
@ConfigurationProperties(prefix = "ticket.wechatpay")
public class WechatPayProperties {

    /** mock | real */
    private String mode = "real";
    private String appId;
    private String mchId;
    private String merchantSerialNumber;
    private String platformSerialNumber = "";
    private String apiV3Key;
    private String notifyUrl;
    private String baseUrl = "https://api.mch.weixin.qq.com";
    private String merchantPrivateKeyPath;
    private String platformPublicKeyPath;
    private String keyDir = "logs/mock-wechatpay";
    private long reconcileIntervalMs = 30000;
    private long reconcileDelaySeconds = 30;
    private int prepayReuseMinutes = 120;

    public boolean isMock() {
        return "mock".equalsIgnoreCase(mode);
    }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    public String getMchId() { return mchId; }
    public void setMchId(String mchId) { this.mchId = mchId; }
    public String getMerchantSerialNumber() { return merchantSerialNumber; }
    public void setMerchantSerialNumber(String merchantSerialNumber) { this.merchantSerialNumber = merchantSerialNumber; }
    public String getPlatformSerialNumber() { return platformSerialNumber; }
    public void setPlatformSerialNumber(String platformSerialNumber) { this.platformSerialNumber = platformSerialNumber; }
    public String getApiV3Key() { return apiV3Key; }
    public void setApiV3Key(String apiV3Key) { this.apiV3Key = apiV3Key; }
    public String getNotifyUrl() { return notifyUrl; }
    public void setNotifyUrl(String notifyUrl) { this.notifyUrl = notifyUrl; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getMerchantPrivateKeyPath() { return merchantPrivateKeyPath; }
    public void setMerchantPrivateKeyPath(String merchantPrivateKeyPath) { this.merchantPrivateKeyPath = merchantPrivateKeyPath; }
    public String getPlatformPublicKeyPath() { return platformPublicKeyPath; }
    public void setPlatformPublicKeyPath(String platformPublicKeyPath) { this.platformPublicKeyPath = platformPublicKeyPath; }
    public String getKeyDir() { return keyDir; }
    public void setKeyDir(String keyDir) { this.keyDir = keyDir; }
    public long getReconcileIntervalMs() { return reconcileIntervalMs; }
    public void setReconcileIntervalMs(long reconcileIntervalMs) { this.reconcileIntervalMs = reconcileIntervalMs; }
    public long getReconcileDelaySeconds() { return reconcileDelaySeconds; }
    public void setReconcileDelaySeconds(long reconcileDelaySeconds) { this.reconcileDelaySeconds = reconcileDelaySeconds; }
    public int getPrepayReuseMinutes() { return prepayReuseMinutes; }
    public void setPrepayReuseMinutes(int prepayReuseMinutes) { this.prepayReuseMinutes = prepayReuseMinutes; }
}
```

- [ ] **步骤 2：启用配置扫描与定时任务**

把 `PaymentServiceApplication.java` 改为：

```java
package com.ticketcloud.payment;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.payment")
@MapperScan("com.ticketcloud.payment.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.payment.client")
@EnableScheduling
public class PaymentServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentServiceApplication.class, args);
    }
}
```

- [ ] **步骤 3：更新 application.yml**

删除原来的：

```yaml
ticket:
  payment:
    # 模拟渠道的成功率，1.0 = 总是成功。调成 0.5 可以演示支付失败路径
    mock-success-rate: 1.0
```

替换为：

```yaml
ticket:
  wechatpay:
    mode: mock
    app-id: wx-mock-appid
    mch-id: "1900000001"
    merchant-serial-number: MOCK-MERCHANT-001
    platform-serial-number: MOCK-PLATFORM-001
    # 32 字节，仅本地 mock 使用；真实环境通过 Nacos/环境变量覆盖
    api-v3-key: 0123456789abcdef0123456789abcdef
    notify-url: http://127.0.0.1:${server.port}/api/payment/notify/wechat
    base-url: http://127.0.0.1:${server.port}/mock/wechatpay
    key-dir: logs/mock-wechatpay
    reconcile-interval-ms: 30000
    reconcile-delay-seconds: 30
    prepay-reuse-minutes: 120
    # real 模式必填
    merchant-private-key-path: ""
    platform-public-key-path: ""
```

在 `spring.kafka` 下增加消费者配置，并在 `spring.kafka.listener` 下增加手动 ack：

```yaml
    consumer:
      # 必须与 order-service 的消费组不同，否则同一条取消事件会被分摊而不是各消费一次
      group-id: ticket-payment-order-cancelled-group
      auto-offset-reset: earliest
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
    listener:
      ack-mode: manual_immediate
```

- [ ] **步骤 4：编译验证**

运行：`mvn -pl ticket-payment-service -am -q -DskipTests compile`

预期：BUILD SUCCESS。

- [ ] **步骤 5：提交检查点**

展示 `git diff --stat`，确认后：

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayProperties.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/PaymentServiceApplication.java \
        ticket-payment-service/src/main/resources/application.yml
git commit -m "feat: add wechat pay configuration"
```

---

## 任务 3：金额换算

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatAmounts.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatAmountsTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.wechat;

import com.ticketcloud.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class WechatAmountsTest {

    @Test
    void converts_yuan_to_fen() {
        assertEquals(9000, WechatAmounts.toFen(new BigDecimal("90.00")));
        assertEquals(1, WechatAmounts.toFen(new BigDecimal("0.01")));
        assertEquals(100, WechatAmounts.toFen(new BigDecimal("1")));
    }

    @Test
    void rejects_more_than_two_decimals() {
        assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("1.005")));
    }

    @Test
    void rejects_null_and_negative() {
        assertThrows(BusinessException.class, () -> WechatAmounts.toFen(null));
        assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("-1.00")));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatAmountsTest test`

预期：编译失败，`WechatAmounts` 不存在。

- [ ] **步骤 3：实现最小代码**

```java
package com.ticketcloud.payment.wechat;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;

import java.math.BigDecimal;

public final class WechatAmounts {

    private WechatAmounts() {}

    /** 元转分；微信只接受整数分，超过两位小数直接拒绝。 */
    public static int toFen(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额非法");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额最多两位小数");
        }
        try {
            return amount.movePointRight(2).intValueExact();
        } catch (ArithmeticException e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额超出范围");
        }
    }
}
```

- [ ] **步骤 4：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatAmountsTest test`

预期：PASS。

- [ ] **步骤 5：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatAmounts.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatAmountsTest.java
git commit -m "feat: add wechat amount conversion"
```

---

## 任务 4：加密基元（签名、验签、AES-GCM、PEM）

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayCrypto.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayCryptoTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;

class WechatPayCryptoTest {

    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String NONCE = "123456789012";
    private final WechatPayCrypto crypto = new WechatPayCrypto();

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    void sign_and_verify_round_trip() throws Exception {
        KeyPair kp = keyPair();
        String message = "POST\n/v3/pay/transactions/native\n1700000000\nabc\n{}\n";
        String signature = crypto.sign(message, kp.getPrivate());

        assertTrue(crypto.verify(message, signature, kp.getPublic()));
        assertFalse(crypto.verify(message + "x", signature, kp.getPublic()));
    }

    @Test
    void aes_gcm_round_trip() {
        String plain = "{\"out_trade_no\":\"PAY1\"}";
        String cipher = crypto.encrypt(plain, API_V3_KEY, "transaction", NONCE);

        assertEquals(plain, crypto.decrypt(cipher, API_V3_KEY, "transaction", NONCE));
    }

    @Test
    void wrong_api_v3_key_fails() {
        String cipher = crypto.encrypt("hello", API_V3_KEY, "transaction", NONCE);

        assertThrows(WechatPayException.class,
                () -> crypto.decrypt(cipher, "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "transaction", NONCE));
    }

    @Test
    void derives_public_key_from_private_key() throws Exception {
        KeyPair kp = keyPair();
        var derived = crypto.derivePublicKey(kp.getPrivate());

        assertEquals(kp.getPublic(), derived);
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPayCryptoTest test`

预期：编译失败，`WechatPayCrypto` 不存在。

- [ ] **步骤 3：实现 WechatPayException**

```java
package com.ticketcloud.payment.wechat;

public class WechatPayException extends RuntimeException {

    private final int httpStatus;
    private final String code;

    public WechatPayException(int httpStatus, String code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public WechatPayException(int httpStatus, String code, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int getHttpStatus() { return httpStatus; }
    public String getCode() { return code; }
}
```

- [ ] **步骤 4：实现 WechatPayCrypto**

```java
package com.ticketcloud.payment.wechat;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import org.springframework.stereotype.Component;

@Component
public class WechatPayCrypto {

    private static final String RSA = "RSA";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;

    public String sign(String message, PrivateKey key) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key);
            signature.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new WechatPayException(500, "SIGN_ERROR", "签名失败", e);
        }
    }

    public boolean verify(String message, String signatureBase64, PublicKey key) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            signature.update(message.getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;
        }
    }

    public String encrypt(String plaintext, String apiV3Key, String associatedData, String nonce) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes(apiV3Key), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(
                    cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "加密失败", e);
        }
    }

    public String decrypt(String ciphertextBase64, String apiV3Key, String associatedData, String nonce) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes(apiV3Key), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertextBase64));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new WechatPayException(400, "DECRYPT_ERROR", "回调数据解密失败", e);
        }
    }

    public KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(RSA);
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "生成密钥失败", e);
        }
    }

    public PublicKey derivePublicKey(PrivateKey privateKey) {
        try {
            RSAPrivateCrtKey crtKey = (RSAPrivateCrtKey) privateKey;
            return KeyFactory.getInstance(RSA)
                    .generatePublic(new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent()));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "推导公钥失败", e);
        }
    }

    public PrivateKey readPrivateKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII)
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(pem);
            return KeyFactory.getInstance(RSA).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "读取私钥失败: " + path, e);
        }
    }

    public PublicKey readPublicKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII)
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(pem);
            return KeyFactory.getInstance(RSA).generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "读取公钥失败: " + path, e);
        }
    }

    public void writePrivateKey(Path path, PrivateKey key) {
        write(path, "-----BEGIN PRIVATE KEY-----", key.getEncoded(), "-----END PRIVATE KEY-----");
    }

    public void writePublicKey(Path path, PublicKey key) {
        write(path, "-----BEGIN PUBLIC KEY-----", key.getEncoded(), "-----END PUBLIC KEY-----");
    }

    private void write(Path path, String begin, byte[] der, String end) {
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(der);
            String pem = begin + "\n" + body + "\n" + end + "\n";
            Files.writeString(path, pem, StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "写入密钥失败: " + path, e);
        }
    }

    private byte[] keyBytes(String apiV3Key) {
        byte[] bytes = apiV3Key == null ? new byte[0] : apiV3Key.getBytes(StandardCharsets.UTF_8);
        if (bytes.length != 32) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "apiV3Key 必须是 32 字节");
        }
        return bytes;
    }
}
```

- [ ] **步骤 5：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPayCryptoTest test`

预期：PASS。

- [ ] **步骤 6：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayCrypto.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayException.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayCryptoTest.java
git commit -m "feat: add wechat pay crypto primitives"
```

---

## 任务 5：密钥管理

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatKeyManager.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatKeyManagerTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WechatKeyManagerTest {

    @TempDir
    Path tempDir;

    private WechatPayProperties mockProps() {
        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setKeyDir(tempDir.toString());
        props.setMerchantSerialNumber("M-SERIAL");
        props.setPlatformSerialNumber("P-SERIAL");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");
        return props;
    }

    @Test
    void mock_mode_generates_keys_and_reloads_them() {
        WechatKeyManager first = new WechatKeyManager(mockProps(), new WechatPayCrypto());
        first.initialize();
        byte[] publicKey = first.merchantPublicKey().getEncoded();

        WechatKeyManager second = new WechatKeyManager(mockProps(), new WechatPayCrypto());
        second.initialize();

        assertArrayEquals(publicKey, second.merchantPublicKey().getEncoded());
        assertEquals("M-SERIAL", second.merchantSerial());
        assertEquals("P-SERIAL", second.platformSerial());
        assertNotNull(second.platformPrivateKey());
    }

    @Test
    void real_mode_requires_key_files() {
        WechatPayProperties props = mockProps();
        props.setMode("real");
        props.setMerchantPrivateKeyPath(tempDir.resolve("missing-merchant.pem").toString());
        props.setPlatformPublicKeyPath(tempDir.resolve("missing-platform.pem").toString());

        WechatKeyManager manager = new WechatKeyManager(props, new WechatPayCrypto());

        assertThrows(WechatPayException.class, manager::initialize);
    }

    @Test
    void rejects_api_v3_key_with_wrong_length() {
        WechatPayProperties props = mockProps();
        props.setApiV3Key("too-short");

        WechatKeyManager manager = new WechatKeyManager(props, new WechatPayCrypto());

        assertThrows(IllegalStateException.class, manager::initialize);
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatKeyManagerTest test`

预期：编译失败，`WechatKeyManager` 不存在。

- [ ] **步骤 3：实现 WechatKeyManager**

```java
package com.ticketcloud.payment.wechat;

import jakarta.annotation.PostConstruct;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;

public class WechatKeyManager {

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;

    private PrivateKey merchantPrivateKey;
    private PublicKey merchantPublicKey;
    private PrivateKey platformPrivateKey;
    private PublicKey platformPublicKey;

    public WechatKeyManager(WechatPayProperties props, WechatPayCrypto crypto) {
        this.props = props;
        this.crypto = crypto;
    }

    @PostConstruct
    public void initialize() {
        validateApiV3Key();
        if (props.isMock()) {
            initializeMockKeys();
        } else {
            initializeRealKeys();
        }
    }

    private void initializeMockKeys() {
        Path dir = Path.of(props.getKeyDir());
        try {
            Files.createDirectories(dir);
            Path merchantPath = dir.resolve("merchant-private-key.pem");
            Path platformPath = dir.resolve("platform-private-key.pem");
            if (Files.notExists(merchantPath)) {
                var keyPair = crypto.generateKeyPair();
                crypto.writePrivateKey(merchantPath, keyPair.getPrivate());
                crypto.writePublicKey(dir.resolve("merchant-public-key.pem"), keyPair.getPublic());
            }
            if (Files.notExists(platformPath)) {
                var keyPair = crypto.generateKeyPair();
                crypto.writePrivateKey(platformPath, keyPair.getPrivate());
                crypto.writePublicKey(dir.resolve("platform-public-key.pem"), keyPair.getPublic());
            }
            merchantPrivateKey = crypto.readPrivateKey(merchantPath);
            merchantPublicKey = crypto.derivePublicKey(merchantPrivateKey);
            platformPrivateKey = crypto.readPrivateKey(platformPath);
            platformPublicKey = crypto.derivePublicKey(platformPrivateKey);
            // 真实模式由商户平台配置；mock 使用固定串
            if (props.getMerchantSerialNumber() == null || props.getMerchantSerialNumber().isBlank()) {
                props.setMerchantSerialNumber("MOCK-MERCHANT-001");
            }
            if (props.getPlatformSerialNumber() == null || props.getPlatformSerialNumber().isBlank()) {
                props.setPlatformSerialNumber("MOCK-PLATFORM-001");
            }
        } catch (Exception e) {
            throw new IllegalStateException("mock 微信支付密钥初始化失败", e);
        }
    }

    private void initializeRealKeys() {
        if (isBlank(props.getMerchantPrivateKeyPath()) || isBlank(props.getPlatformPublicKeyPath())) {
            throw new IllegalStateException(
                    "real 模式必须配置 ticket.wechatpay.merchant-private-key-path 与 platform-public-key-path");
        }
        merchantPrivateKey = crypto.readPrivateKey(Path.of(props.getMerchantPrivateKeyPath()));
        merchantPublicKey = crypto.derivePublicKey(merchantPrivateKey);
        platformPublicKey = crypto.readPublicKey(Path.of(props.getPlatformPublicKeyPath()));
    }

    private void validateApiV3Key() {
        if (props.getApiV3Key() == null
                || props.getApiV3Key().getBytes(StandardCharsets.UTF_8).length != 32) {
            throw new IllegalStateException("ticket.wechatpay.api-v3-key 必须是 32 字节");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public PrivateKey merchantPrivateKey() { return merchantPrivateKey; }
    public PublicKey merchantPublicKey() { return merchantPublicKey; }
    public PrivateKey platformPrivateKey() { return platformPrivateKey; }
    public PublicKey platformPublicKey() { return platformPublicKey; }
    public String merchantSerial() { return props.getMerchantSerialNumber(); }
    public String platformSerial() { return props.getPlatformSerialNumber(); }
}
```

- [ ] **步骤 4：加上 @Component 让 Spring 注入**

在类上方增加：

```java
import org.springframework.stereotype.Component;

@Component
public class WechatKeyManager {
```

- [ ] **步骤 5：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatKeyManagerTest test`

预期：PASS。

- [ ] **步骤 6：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatKeyManager.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatKeyManagerTest.java
git commit -m "feat: add wechat key manager with mock bootstrap"
```

---

## 任务 6：APIv3 签名器

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPaySigner.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPaySignerTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WechatPaySignerTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    void request_authorization_can_be_verified() throws Exception {
        KeyPair kp = keyPair();
        String authorization = signer.authorization(
                "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", "M-SERIAL", kp.getPrivate());

        assertDoesNotThrow(() -> signer.verifyRequest(
                authorization, "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", kp.getPublic()));
    }

    @Test
    void tampered_body_fails_request_verification() throws Exception {
        KeyPair kp = keyPair();
        String authorization = signer.authorization(
                "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", "M-SERIAL", kp.getPrivate());

        WechatPayException e = assertThrows(WechatPayException.class, () -> signer.verifyRequest(
                authorization, "POST", "/v3/pay/transactions/native", "{\"a\":2}",
                "1900000001", kp.getPublic()));
        assertEquals(401, e.getHttpStatus());
    }

    @Test
    void response_headers_can_be_verified() throws Exception {
        KeyPair kp = keyPair();
        String body = "{\"code_url\":\"weixin://x\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, body, "P-SERIAL", kp.getPrivate());

        assertDoesNotThrow(() -> signer.verifyResponse(headers, body, kp.getPublic(), "P-SERIAL"));
    }

    @Test
    void old_timestamp_is_rejected() throws Exception {
        KeyPair kp = keyPair();
        String body = "{}";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000 - 600);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", kp.getPrivate());
        HttpHeaders headers = new HttpHeaders();
        headers.set("Wechatpay-Timestamp", timestamp);
        headers.set("Wechatpay-Nonce", nonce);
        headers.set("Wechatpay-Signature", signature);
        headers.set("Wechatpay-Serial", "P-SERIAL");

        assertThrows(WechatPayException.class,
                () -> signer.verifyResponse(headers, body, kp.getPublic(), "P-SERIAL"));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPaySignerTest test`

预期：编译失败，`WechatPaySigner` 不存在。

- [ ] **步骤 3：实现 WechatPaySigner**

```java
package com.ticketcloud.payment.wechat;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class WechatPaySigner {

    private static final String AUTH_PREFIX = "WECHATPAY2-SHA256-RSA2048 ";
    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private final WechatPayCrypto crypto;

    public WechatPaySigner(WechatPayCrypto crypto) {
        this.crypto = crypto;
    }

    public String authorization(String method, String path, String body,
                                String mchId, String serial, PrivateKey privateKey) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String message = message(method, path, timestamp, nonce, body);
        String signature = crypto.sign(message, privateKey);
        return AUTH_PREFIX
                + "mchid=\"" + mchId + "\","
                + "nonce_str=\"" + nonce + "\","
                + "signature=\"" + signature + "\","
                + "timestamp=\"" + timestamp + "\","
                + "serial_no=\"" + serial + "\"";
    }

    public void verifyRequest(String authorization, String method, String path, String body,
                              String expectedMchId, PublicKey publicKey) {
        Map<String, String> params = parse(authorization);
        if (!expectedMchId.equals(params.get("mchid"))) {
            throw new WechatPayException(401, "SIGN_ERROR", "mchid 不匹配");
        }
        long requestTime;
        try {
            requestTime = Long.parseLong(params.get("timestamp"));
        } catch (Exception e) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求时间戳格式错误");
        }
        long now = System.currentTimeMillis() / 1000;
        if (Math.abs(now - requestTime) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求时间戳超出允许范围");
        }
        String message = message(method, path, params.get("timestamp"), params.get("nonce_str"), body);
        if (!crypto.verify(message, params.get("signature"), publicKey)) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求签名验证失败");
        }
    }

    public void verifyResponse(HttpHeaders headers, String body, PublicKey publicKey, String expectedSerial) {
        String timestamp = headers.getFirst("Wechatpay-Timestamp");
        String nonce = headers.getFirst("Wechatpay-Nonce");
        String signature = headers.getFirst("Wechatpay-Signature");
        String serial = headers.getFirst("Wechatpay-Serial");
        if (timestamp == null || nonce == null || signature == null) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答缺少签名头");
        }
        long now = System.currentTimeMillis() / 1000;
        long responseTime;
        try {
            responseTime = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答时间戳格式错误");
        }
        if (Math.abs(now - responseTime) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答时间戳超出允许范围");
        }
        if (expectedSerial != null && !expectedSerial.isBlank() && !expectedSerial.equals(serial)) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信平台证书序列号不匹配");
        }
        String message = timestamp + "\n" + nonce + "\n" + body + "\n";
        if (!crypto.verify(message, signature, publicKey)) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答签名验证失败");
        }
    }

    public void signResponseHeaders(HttpHeaders headers, String body, String serial, PrivateKey privateKey) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", privateKey);
        headers.set("Wechatpay-Timestamp", timestamp);
        headers.set("Wechatpay-Nonce", nonce);
        headers.set("Wechatpay-Signature", signature);
        headers.set("Wechatpay-Serial", serial);
    }

    private String message(String method, String path, String timestamp, String nonce, String body) {
        return method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";
    }

    private Map<String, String> parse(String authorization) {
        if (authorization == null || !authorization.startsWith(AUTH_PREFIX)) {
            throw new WechatPayException(401, "SIGN_ERROR", "Authorization 头格式错误");
        }
        Map<String, String> params = new HashMap<>();
        for (String part : authorization.substring(AUTH_PREFIX.length()).split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                params.put(part.substring(0, eq).trim(),
                        part.substring(eq + 1).trim().replace("\"", ""));
            }
        }
        return params;
    }
}
```

- [ ] **步骤 4：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPaySignerTest test`

预期：PASS。

- [ ] **步骤 5：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPaySigner.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPaySignerTest.java
git commit -m "feat: add wechat api v3 signer"
```

---

## 任务 7：APIv3 HTTP 客户端与业务封装

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat/NativePrepayRequest.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat/NativePrepayResponse.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat/WechatTransaction.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayHttpClient.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayClient.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayClientTest.java`

- [ ] **步骤 1：创建 DTO**

`NativePrepayRequest.java`：

```java
package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class NativePrepayRequest {

    private String appid;
    private String mchid;
    private String description;
    @JsonProperty("out_trade_no")
    private String outTradeNo;
    @JsonProperty("time_expire")
    private String timeExpire;
    @JsonProperty("notify_url")
    private String notifyUrl;
    private Amount amount;
    private String attach;

    public static class Amount {
        private int total;
        private String currency = "CNY";

        public Amount() {}
        public Amount(int total, String currency) {
            this.total = total;
            this.currency = currency;
        }

        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }
    }

    public NativePrepayRequest() {}

    public NativePrepayRequest(String appid, String mchid, String description, String outTradeNo,
                               String timeExpire, String notifyUrl, int totalFen, String attach) {
        this.appid = appid;
        this.mchid = mchid;
        this.description = description;
        this.outTradeNo = outTradeNo;
        this.timeExpire = timeExpire;
        this.notifyUrl = notifyUrl;
        this.amount = new Amount(totalFen, "CNY");
        this.attach = attach;
    }

    public String getAppid() { return appid; }
    public void setAppid(String appid) { this.appid = appid; }
    public String getMchid() { return mchid; }
    public void setMchid(String mchid) { this.mchid = mchid; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getOutTradeNo() { return outTradeNo; }
    public void setOutTradeNo(String outTradeNo) { this.outTradeNo = outTradeNo; }
    public String getTimeExpire() { return timeExpire; }
    public void setTimeExpire(String timeExpire) { this.timeExpire = timeExpire; }
    public String getNotifyUrl() { return notifyUrl; }
    public void setNotifyUrl(String notifyUrl) { this.notifyUrl = notifyUrl; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
    public String getAttach() { return attach; }
    public void setAttach(String attach) { this.attach = attach; }
}
```

`NativePrepayResponse.java`：

```java
package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class NativePrepayResponse {

    @JsonProperty("prepay_id")
    private String prepayId;
    @JsonProperty("code_url")
    private String codeUrl;

    public String getPrepayId() { return prepayId; }
    public void setPrepayId(String prepayId) { this.prepayId = prepayId; }
    public String getCodeUrl() { return codeUrl; }
    public void setCodeUrl(String codeUrl) { this.codeUrl = codeUrl; }
}
```

`WechatTransaction.java`：

```java
package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class WechatTransaction {

    private String appid;
    private String mchid;
    @JsonProperty("out_trade_no")
    private String outTradeNo;
    @JsonProperty("transaction_id")
    private String transactionId;
    @JsonProperty("trade_type")
    private String tradeType;
    @JsonProperty("trade_state")
    private String tradeState;
    @JsonProperty("trade_state_desc")
    private String tradeStateDesc;
    @JsonProperty("success_time")
    private String successTime;
    private Amount amount;
    private Payer payer;

    public static class Amount {
        private int total;
        @JsonProperty("payer_total")
        private Integer payerTotal;
        private String currency;

        public Amount() {}
        public Amount(int total, String currency) {
            this.total = total;
            this.currency = currency;
        }

        public int getTotal() { return total; }
        public void setTotal(int total) { this.total = total; }
        public Integer getPayerTotal() { return payerTotal; }
        public void setPayerTotal(Integer payerTotal) { this.payerTotal = payerTotal; }
        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }
    }

    public static class Payer {
        private String openid;

        public Payer() {}
        public Payer(String openid) { this.openid = openid; }

        public String getOpenid() { return openid; }
        public void setOpenid(String openid) { this.openid = openid; }
    }

    public String getAppid() { return appid; }
    public void setAppid(String appid) { this.appid = appid; }
    public String getMchid() { return mchid; }
    public void setMchid(String mchid) { this.mchid = mchid; }
    public String getOutTradeNo() { return outTradeNo; }
    public void setOutTradeNo(String outTradeNo) { this.outTradeNo = outTradeNo; }
    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }
    public String getTradeType() { return tradeType; }
    public void setTradeType(String tradeType) { this.tradeType = tradeType; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public String getTradeStateDesc() { return tradeStateDesc; }
    public void setTradeStateDesc(String tradeStateDesc) { this.tradeStateDesc = tradeStateDesc; }
    public String getSuccessTime() { return successTime; }
    public void setSuccessTime(String successTime) { this.successTime = successTime; }
    public Amount getAmount() { return amount; }
    public void setAmount(Amount amount) { this.amount = amount; }
    public Payer getPayer() { return payer; }
    public void setPayer(Payer payer) { this.payer = payer; }
}
```

- [ ] **步骤 2：先写失败测试**

```java
package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class WechatPayClientTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private WechatPayProperties props() {
        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setBaseUrl("http://mock.local/mock/wechatpay");
        props.setMchId("1900000001");
        props.setPlatformSerialNumber("P-SERIAL");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");
        return props;
    }

    @Test
    void prepay_sends_signed_request_and_verifies_response() throws Exception {
        KeyPair merchant = keyPair();
        KeyPair platform = keyPair();
        WechatPayProperties props = props();

        WechatKeyManager keys = mock(WechatKeyManager.class);
        when(keys.merchantPrivateKey()).thenReturn(merchant.getPrivate());
        when(keys.merchantSerial()).thenReturn("M-SERIAL");
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WechatPayHttpClient http = new WechatPayHttpClient(builder, props, signer, keys, objectMapper);
        WechatPayClient client = new WechatPayClient(http, props, objectMapper);

        String responseBody = "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=abc\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, responseBody, "P-SERIAL", platform.getPrivate());

        server.expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", org.hamcrest.Matchers.startsWith("WECHATPAY2-SHA256-RSA2048")))
                .andExpect(jsonPath("$.out_trade_no").value("PAY1"))
                .andExpect(jsonPath("$.amount.total").value(9000))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON).headers(headers));

        NativePrepayResponse response = client.prepayNative(new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1"));

        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        server.verify();
    }

    @Test
    void tampered_response_signature_is_rejected() throws Exception {
        KeyPair merchant = keyPair();
        KeyPair platform = keyPair();
        WechatPayProperties props = props();

        WechatKeyManager keys = mock(WechatKeyManager.class);
        when(keys.merchantPrivateKey()).thenReturn(merchant.getPrivate());
        when(keys.merchantSerial()).thenReturn("M-SERIAL");
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WechatPayHttpClient http = new WechatPayHttpClient(builder, props, signer, keys, objectMapper);
        WechatPayClient client = new WechatPayClient(http, props, objectMapper);

        String responseBody = "{\"code_url\":\"weixin://x\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, responseBody, "P-SERIAL", platform.getPrivate());

        server.expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andRespond(withSuccess(responseBody + "tampered", MediaType.APPLICATION_JSON).headers(headers));

        assertThrows(WechatPayException.class, () -> client.prepayNative(new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1")));
    }
}
```

- [ ] **步骤 3：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPayClientTest test`

预期：编译失败，`WechatPayHttpClient` / `WechatPayClient` 不存在。

- [ ] **步骤 4：实现 WechatPayHttpClient**

```java
package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;

@Component
public class WechatPayHttpClient {

    private final RestClient restClient;
    private final WechatPayProperties props;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;

    public WechatPayHttpClient(RestClient.Builder builder,
                               WechatPayProperties props,
                               WechatPaySigner signer,
                               WechatKeyManager keys,
                               ObjectMapper objectMapper) {
        this.restClient = builder.build();
        this.props = props;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
    }

    public String execute(HttpMethod method, String path, Object body) {
        String bodyJson = body == null ? "" : write(body);
        URI uri = URI.create(props.getBaseUrl() + path);
        String signPath = uri.getRawPath()
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        String authorization = signer.authorization(
                method.name(), signPath, bodyJson, props.getMchId(),
                keys.merchantSerial(), keys.merchantPrivateKey());

        RestClient.RequestBodySpec spec = restClient.method(method).uri(uri)
                .header("Authorization", authorization)
                .header("Accept", "application/json");
        if (!bodyJson.isEmpty()) {
            spec = spec.contentType(MediaType.APPLICATION_JSON).body(bodyJson);
        }

        return spec.exchange((request, response) -> {
            String responseBody = response.bodyTo(String.class);
            String safeBody = responseBody == null ? "" : responseBody;
            String expectedSerial = props.isMock() ? keys.platformSerial() : null;
            signer.verifyResponse(response.getHeaders(), safeBody,
                    keys.platformPublicKey(), expectedSerial);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw error(response.getStatusCode().value(), safeBody);
            }
            return safeBody;
        });
    }

    private String write(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "请求序列化失败", e);
        }
    }

    private WechatPayException error(int statusCode, String body) {
        try {
            JsonNode node = objectMapper.readTree(body);
            return new WechatPayException(statusCode,
                    node.path("code").asText("SYSTEM_ERROR"),
                    node.path("message").asText("微信支付接口调用失败"));
        } catch (Exception e) {
            return new WechatPayException(statusCode, "SYSTEM_ERROR", "微信支付接口调用失败");
        }
    }
}
```

- [ ] **步骤 5：实现 WechatPayClient**

```java
package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class WechatPayClient {

    private final WechatPayHttpClient http;
    private final WechatPayProperties props;
    private final ObjectMapper objectMapper;

    public WechatPayClient(WechatPayHttpClient http,
                           WechatPayProperties props,
                           ObjectMapper objectMapper) {
        this.http = http;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    public NativePrepayResponse prepayNative(NativePrepayRequest request) {
        String json = http.execute(HttpMethod.POST, "/v3/pay/transactions/native", request);
        return read(json, NativePrepayResponse.class);
    }

    public WechatTransaction queryByOutTradeNo(String outTradeNo) {
        String path = "/v3/pay/transactions/out-trade-no/" + outTradeNo
                + "?mchid=" + props.getMchId();
        String json = http.execute(HttpMethod.GET, path, null);
        return read(json, WechatTransaction.class);
    }

    public void close(String outTradeNo) {
        String path = "/v3/pay/transactions/out-trade-no/" + outTradeNo + "/close";
        http.execute(HttpMethod.POST, path, Map.of("mchid", props.getMchId()));
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "微信应答解析失败", e);
        }
    }
}
```

- [ ] **步骤 6：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPayClientTest test`

预期：PASS。

- [ ] **步骤 7：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayHttpClient.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayClient.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayClientTest.java
git commit -m "feat: add wechat api v3 http client"
```

---

## 任务 8：prepay 接口与支付单生命周期

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PrepayResponse.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PaymentStatusResponse.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentService.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/controller/PaymentController.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PayRequest.java`
- 重写：`ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentServiceTest.java`

- [ ] **步骤 1：创建响应 DTO**

`PrepayResponse.java`：

```java
package com.ticketcloud.payment.dto;

import java.time.LocalDateTime;

public class PrepayResponse {

    private String paymentNo;
    private String codeUrl;
    private LocalDateTime expiresAt;
    private boolean mock;

    public PrepayResponse() {}

    public PrepayResponse(String paymentNo, String codeUrl, LocalDateTime expiresAt, boolean mock) {
        this.paymentNo = paymentNo;
        this.codeUrl = codeUrl;
        this.expiresAt = expiresAt;
        this.mock = mock;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getCodeUrl() { return codeUrl; }
    public void setCodeUrl(String codeUrl) { this.codeUrl = codeUrl; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public boolean isMock() { return mock; }
    public void setMock(boolean mock) { this.mock = mock; }
}
```

`PaymentStatusResponse.java`：

```java
package com.ticketcloud.payment.dto;

import java.time.LocalDateTime;

public class PaymentStatusResponse {

    private String paymentNo;
    private String orderNo;
    private String status;
    private String tradeState;
    private LocalDateTime paidAt;

    public PaymentStatusResponse() {}

    public PaymentStatusResponse(String paymentNo, String orderNo, String status,
                                 String tradeState, LocalDateTime paidAt) {
        this.paymentNo = paymentNo;
        this.orderNo = orderNo;
        this.status = status;
        this.tradeState = tradeState;
        this.paidAt = paidAt;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
}
```

- [ ] **步骤 2：先重写失败测试**

把 `PaymentServiceTest.java` 整体替换为：

```java
package com.ticketcloud.payment.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentServiceTest {

    private PaymentMapper paymentMapper;
    private OrderClient orderClient;
    private WechatPayClient wechatPayClient;
    private WechatPayProperties props;
    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentMapper = mock(PaymentMapper.class);
        orderClient = mock(OrderClient.class);
        wechatPayClient = mock(WechatPayClient.class);
        props = new WechatPayProperties();
        props.setMode("mock");
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setNotifyUrl("http://localhost/notify");
        props.setPrepayReuseMinutes(120);
        paymentService = new PaymentService(paymentMapper, orderClient, wechatPayClient,
                props, new SimpleMeterRegistry());
    }

    private OrderView order(String status, Long userId) {
        OrderView o = new OrderView();
        o.setOrderNo("20261101120000ABCD");
        o.setUserId(userId);
        o.setTotalAmount(new BigDecimal("90.00"));
        o.setStatus(status);
        o.setExpireAt(LocalDateTime.now().plusMinutes(15));
        return o;
    }

    @Test
    void prepay_rejects_unknown_order() {
        when(orderClient.getOrder("X")).thenReturn(Result.error(ResultCode.NOT_FOUND, "订单不存在"));

        assertThrows(BusinessException.class, () -> paymentService.prepay(1L, "X"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void prepay_rejects_order_that_is_not_pending() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PAID", 1L)));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void prepay_rejects_other_users_order() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 2L)));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
    }

    @Test
    void prepay_rejects_expired_order() {
        OrderView order = order("PENDING_PAYMENT", 1L);
        order.setExpireAt(LocalDateTime.now().minusMinutes(1));
        when(orderClient.getOrder("20261101120000ABCD")).thenReturn(Result.success(order));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
    }

    @Test
    void prepay_creates_payment_and_returns_code_url() {
        String orderNo = "20261101120000ABCD";
        when(orderClient.getOrder(orderNo))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        var prepay = new com.ticketcloud.payment.dto.wechat.NativePrepayResponse();
        prepay.setCodeUrl("weixin://wxpay/bizpayurl?pr=abc");
        when(wechatPayClient.prepayNative(any())).thenReturn(prepay);

        PrepayResponse response = paymentService.prepay(1L, orderNo);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment inserted = captor.getValue();
        assertEquals(orderNo, inserted.getOrderNo());
        assertEquals("INIT", inserted.getStatus());
        assertEquals("WECHAT", inserted.getChannel());
        assertTrue(inserted.getPaymentNo().startsWith("PAY"));

        verify(paymentMapper).updateById(argThat(p ->
                "weixin://wxpay/bizpayurl?pr=abc".equals(p.getCodeUrl())));
        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        assertTrue(response.isMock());
    }

    @Test
    void prepay_reuses_existing_init_payment() {
        Payment existing = new Payment();
        existing.setPaymentNo("PAY-EXISTING");
        existing.setOrderNo("20261101120000ABCD");
        existing.setCodeUrl("weixin://existing");
        existing.setStatus("INIT");
        existing.setCreatedAt(LocalDateTime.now());

        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(existing);

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("PAY-EXISTING", response.getPaymentNo());
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(wechatPayClient, never()).prepayNative(any());
    }

    @Test
    void prepay_completes_stale_init_without_code_url() {
        Payment stale = existing();
        stale.setCodeUrl(null);
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(stale);
        var prepay = new com.ticketcloud.payment.dto.wechat.NativePrepayResponse();
        prepay.setCodeUrl("weixin://wxpay/bizpayurl?pr=recovered");
        when(wechatPayClient.prepayNative(any())).thenReturn(prepay);

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("weixin://wxpay/bizpayurl?pr=recovered", response.getCodeUrl());
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(paymentMapper).updateById(argThat(p ->
                "weixin://wxpay/bizpayurl?pr=recovered".equals(p.getCodeUrl())));
    }

    @Test
    void prepay_returns_existing_payment_on_duplicate_key() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any()))
                .thenReturn(null)
                .thenReturn(existing());
        when(paymentMapper.insert(any(Payment.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("PAY-EXISTING", response.getPaymentNo());
        verify(wechatPayClient, never()).prepayNative(any());
    }

    private Payment existing() {
        Payment p = new Payment();
        p.setPaymentNo("PAY-EXISTING");
        p.setOrderNo("20261101120000ABCD");
        p.setCodeUrl("weixin://existing");
        p.setStatus("INIT");
        p.setCreatedAt(LocalDateTime.now());
        return p;
    }
}
```

- [ ] **步骤 3：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentServiceTest test`

预期：编译失败，`PaymentService.prepay` / 新构造函数不存在。

- [ ] **步骤 4：重写 PaymentService**

```java
package com.ticketcloud.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PaymentStatusResponse;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@RefreshScope
@Service
public class PaymentService {

    public static final String TOPIC_PAYMENT_SUCCEEDED = "ticket.payment.succeeded";

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final PaymentMapper paymentMapper;
    private final OrderClient orderClient;
    private final WechatPayClient wechatPayClient;
    private final WechatPayProperties props;
    private final MeterRegistry meterRegistry;

    public PaymentService(PaymentMapper paymentMapper,
                          OrderClient orderClient,
                          WechatPayClient wechatPayClient,
                          WechatPayProperties props,
                          MeterRegistry meterRegistry) {
        this.paymentMapper = paymentMapper;
        this.orderClient = orderClient;
        this.wechatPayClient = wechatPayClient;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    public PrepayResponse prepay(Long userId, String orderNo) {
        OrderView order = ResultChecks.value(orderClient.getOrder(orderNo));
        if (!"PENDING_PAYMENT".equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "订单状态不是待支付，当前为 " + order.getStatus());
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付该订单");
        }
        if (order.getExpireAt() != null && order.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "订单已过期，请重新下单");
        }

        // 已有 INIT 流水就复用；code_url 为空说明上次下单中途崩溃，继续补下单。
        Payment payment = findActiveInit(orderNo);
        if (payment == null) {
            payment = new Payment();
            payment.setPaymentNo(generatePaymentNo());
            payment.setOrderNo(orderNo);
            payment.setUserId(userId);
            payment.setAmount(order.getTotalAmount());
            payment.setChannel("WECHAT");
            payment.setStatus("INIT");
            payment.setTradeState("NOTPAY");

            try {
                paymentMapper.insert(payment);
            } catch (DuplicateKeyException e) {
                payment = findActiveInit(orderNo);
                if (payment == null) {
                    throw new BusinessException(ResultCode.SYSTEM_ERROR, "支付单创建冲突，请重试");
                }
            }
        }
        if (payment.getCodeUrl() != null) {
            return toResponse(payment);
        }

        try {
            LocalDateTime expireAt = order.getExpireAt() == null
                    ? LocalDateTime.now().plusMinutes(15) : order.getExpireAt();
            NativePrepayResponse wx = wechatPayClient.prepayNative(new NativePrepayRequest(
                    props.getAppId(), props.getMchId(), "电影票 " + orderNo,
                    payment.getPaymentNo(),
                    expireAt.withNano(0).atZone(ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                    props.getNotifyUrl(), com.ticketcloud.payment.wechat.WechatAmounts.toFen(payment.getAmount()),
                    orderNo));
            payment.setPrepayId(wx.getPrepayId());
            payment.setCodeUrl(wx.getCodeUrl());
            payment.setTradeState("NOTPAY");
            paymentMapper.updateById(payment);
            meterRegistry.counter("ticket.payment.prepay", "result", "success").increment();
            return toResponse(payment);
        } catch (RuntimeException e) {
            payment.setStatus("FAILED");
            paymentMapper.updateById(payment);
            meterRegistry.counter("ticket.payment.prepay", "result", "failed").increment();
            log.error("微信下单失败 orderNo={} paymentNo={}", orderNo, payment.getPaymentNo(), e);
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付下单失败，请稍后重试");
        }
    }

    public PaymentStatusResponse getPayment(Long userId, String paymentNo) {
        Payment payment = findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if (!payment.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看该支付单");
        }
        return new PaymentStatusResponse(payment.getPaymentNo(), payment.getOrderNo(),
                payment.getStatus(), payment.getTradeState(), payment.getPaidAt());
    }

    public Payment findByPaymentNo(String paymentNo) {
        return paymentMapper.selectOne(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getPaymentNo, paymentNo));
    }

    public Payment findActiveInit(String orderNo) {
        return paymentMapper.selectOne(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getOrderNo, orderNo)
                .eq(Payment::getStatus, "INIT")
                .orderByDesc(Payment::getId)
                .last("LIMIT 1"));
    }

    public List<Payment> findReconcileCandidates(int limit) {
        LocalDateTime now = LocalDateTime.now();
        return paymentMapper.selectList(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getStatus, "INIT")
                .lt(Payment::getCreatedAt, now.minusSeconds(props.getReconcileDelaySeconds()))
                .gt(Payment::getCreatedAt, now.minusHours(24))
                .orderByAsc(Payment::getId)
                .last("LIMIT " + limit));
    }

    public void markClosed(String paymentNo, String tradeState) {
        Payment patch = new Payment();
        patch.setStatus("CLOSED");
        patch.setTradeState(tradeState == null ? "CLOSED" : tradeState);
        paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .eq(Payment::getStatus, "INIT"));
    }

    private PrepayResponse toResponse(Payment payment) {
        LocalDateTime createdAt = payment.getCreatedAt() == null
                ? LocalDateTime.now() : payment.getCreatedAt();
        return new PrepayResponse(payment.getPaymentNo(), payment.getCodeUrl(),
                createdAt.plusMinutes(props.getPrepayReuseMinutes()), props.isMock());
    }

    private String generatePaymentNo() {
        return "PAY" + LocalDateTime.now().format(NO_FMT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
```

- [ ] **步骤 5：替换 PaymentController**

```java
package com.ticketcloud.payment.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.PayRequest;
import com.ticketcloud.payment.dto.PaymentStatusResponse;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payment")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/prepay")
    public Result<PrepayResponse> prepay(@Valid @RequestBody PayRequest req,
                                         HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(paymentService.prepay(userId, req.getOrderNo()));
    }

    @GetMapping("/{paymentNo}")
    public Result<PaymentStatusResponse> status(@PathVariable String paymentNo,
                                                HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(paymentService.getPayment(userId, paymentNo));
    }
}
```

- [ ] **步骤 6：更新 PayRequest 注释与默认渠道**

```java
package com.ticketcloud.payment.dto;

import jakarta.validation.constraints.NotBlank;

public class PayRequest {

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    /** 当前只支持 WECHAT；保留字段用于后续扩展 */
    private String channel = "WECHAT";

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
}
```

- [ ] **步骤 7：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentServiceTest test`

预期：PASS。

- [ ] **步骤 8：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PrepayResponse.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PaymentStatusResponse.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/PayRequest.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentService.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/controller/PaymentController.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentServiceTest.java
git commit -m "feat: add wechat native prepay flow"
```

---

## 任务 9：回调验签、解密与结算

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat/WechatNotifyRequest.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayCallbackVerifier.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentSettlementService.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/controller/PaymentNotifyController.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayCallbackVerifierTest.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentSettlementServiceTest.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/controller/PaymentNotifyControllerTest.java`

- [ ] **步骤 1：创建回调 DTO**

`WechatNotifyRequest.java`：

```java
package com.ticketcloud.payment.dto.wechat;

import com.fasterxml.jackson.annotation.JsonProperty;

public class WechatNotifyRequest {

    private String id;
    @JsonProperty("event_type")
    private String eventType;
    @JsonProperty("resource_type")
    private String resourceType;
    private Resource resource;

    public static class Resource {
        @JsonProperty("original_type")
        private String originalType;
        private String algorithm;
        private String ciphertext;
        @JsonProperty("associated_data")
        private String associatedData;
        private String nonce;

        public Resource() {}

        public Resource(String originalType, String algorithm, String ciphertext,
                        String associatedData, String nonce) {
            this.originalType = originalType;
            this.algorithm = algorithm;
            this.ciphertext = ciphertext;
            this.associatedData = associatedData;
            this.nonce = nonce;
        }

        public String getOriginalType() { return originalType; }
        public void setOriginalType(String originalType) { this.originalType = originalType; }
        public String getAlgorithm() { return algorithm; }
        public void setAlgorithm(String algorithm) { this.algorithm = algorithm; }
        public String getCiphertext() { return ciphertext; }
        public void setCiphertext(String ciphertext) { this.ciphertext = ciphertext; }
        public String getAssociatedData() { return associatedData; }
        public void setAssociatedData(String associatedData) { this.associatedData = associatedData; }
        public String getNonce() { return nonce; }
        public void setNonce(String nonce) { this.nonce = nonce; }
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getResourceType() { return resourceType; }
    public void setResourceType(String resourceType) { this.resourceType = resourceType; }
    public Resource getResource() { return resource; }
    public void setResource(Resource resource) { this.resource = resource; }
}
```

- [ ] **步骤 2：先写回调验签失败测试**

`WechatPayCallbackVerifierTest.java`：

```java
package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatPayCallbackVerifierTest {

    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private WechatKeyManager keys;
    private KeyPair platform;
    private WechatPayCallbackVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        platform = generator.generateKeyPair();

        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setApiV3Key(API_V3_KEY);
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setPlatformSerialNumber("P-SERIAL");

        keys = mock(WechatKeyManager.class);
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformPrivateKey()).thenReturn(platform.getPrivate());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        verifier = new WechatPayCallbackVerifier(props, crypto, signer, keys, objectMapper);
    }

    private String signedBody(String plainTransaction) throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String cipher = crypto.encrypt(plainTransaction, API_V3_KEY, "transaction", nonce);
        WechatNotifyRequest request = new WechatNotifyRequest();
        request.setId("EV1");
        request.setEventType("TRANSACTION.SUCCESS");
        request.setResourceType("encrypt-resource");
        request.setResource(new WechatNotifyRequest.Resource(
                "transaction", "AEAD_AES_256_GCM", cipher, "transaction", nonce));
        return objectMapper.writeValueAsString(request);
    }

    private String[] signedHeaders(String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", platform.getPrivate());
        return new String[]{signature, timestamp, nonce};
    }

    @Test
    void verifies_and_decrypts_transaction() throws Exception {
        String plain = "{\"appid\":\"wx-app\",\"mchid\":\"1900000001\","
                + "\"out_trade_no\":\"PAY1\",\"trade_state\":\"SUCCESS\","
                + "\"transaction_id\":\"TX1\",\"amount\":{\"total\":9000,\"currency\":\"CNY\"}}";
        String body = signedBody(plain);
        String[] headers = signedHeaders(body);

        WechatTransaction tx = verifier.verify(body, headers[0], headers[1], headers[2], "P-SERIAL");

        assertNotNull(tx);
        assertEquals("PAY1", tx.getOutTradeNo());
        assertEquals("SUCCESS", tx.getTradeState());
        assertEquals(9000, tx.getAmount().getTotal());
    }

    @Test
    void tampered_body_is_rejected() throws Exception {
        String body = signedBody("{}");
        String[] headers = signedHeaders(body);

        WechatPayException e = assertThrows(WechatPayException.class,
                () -> verifier.verify(body + " ", headers[0], headers[1], headers[2], "P-SERIAL"));
        assertEquals(401, e.getHttpStatus());
    }

    @Test
    void old_timestamp_is_rejected() throws Exception {
        String body = signedBody("{}");
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000 - 600);
        String nonce = "abcdefghijkl";
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", platform.getPrivate());

        assertThrows(WechatPayException.class,
                () -> verifier.verify(body, signature, timestamp, nonce, "P-SERIAL"));
    }
}
```

- [ ] **步骤 3：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WechatPayCallbackVerifierTest test`

预期：编译失败，`WechatPayCallbackVerifier` 不存在。

- [ ] **步骤 4：实现 WechatPayCallbackVerifier**

```java
package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class WechatPayCallbackVerifier {

    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;

    public WechatPayCallbackVerifier(WechatPayProperties props,
                                     WechatPayCrypto crypto,
                                     WechatPaySigner signer,
                                     WechatKeyManager keys,
                                     ObjectMapper objectMapper) {
        this.props = props;
        this.crypto = crypto;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
    }

    /**
     * 返回 null 表示事件类型不需要处理（仍然验签成功）。
     */
    public WechatTransaction verify(String rawBody, String signature, String timestamp,
                                    String nonce, String serial) {
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调时间戳格式错误");
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调时间戳超出允许范围");
        }
        if (props.isMock() && !keys.platformSerial().equals(serial)) {
            throw new WechatPayException(401, "SIGN_ERROR", "平台证书序列号不匹配");
        }
        String message = timestamp + "\n" + nonce + "\n" + rawBody + "\n";
        if (!crypto.verify(message, signature, keys.platformPublicKey())) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调签名验证失败");
        }

        WechatNotifyRequest request;
        try {
            request = objectMapper.readValue(rawBody, WechatNotifyRequest.class);
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "回调报文解析失败");
        }
        if (!"TRANSACTION.SUCCESS".equals(request.getEventType())) {
            return null;
        }
        try {
            String plain = crypto.decrypt(request.getResource().getCiphertext(),
                    props.getApiV3Key(),
                    request.getResource().getAssociatedData(),
                    request.getResource().getNonce());
            return objectMapper.readValue(plain, WechatTransaction.class);
        } catch (WechatPayException e) {
            throw e;
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "回调交易数据解析失败");
        }
    }
}
```

- [ ] **步骤 5：先写结算测试**

`PaymentSettlementServiceTest.java`：

```java
package com.ticketcloud.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentSettlementServiceTest {

    private PaymentService paymentService;
    private PaymentMapper paymentMapper;
    private KafkaTemplate<String, String> kafka;
    private PaymentSettlementService settlement;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        paymentService = mock(PaymentService.class);
        paymentMapper = mock(PaymentMapper.class);
        kafka = mock(KafkaTemplate.class);

        WechatPayProperties props = new WechatPayProperties();
        props.setAppId("wx-app");
        props.setMchId("1900000001");

        settlement = new PaymentSettlementService(paymentService, paymentMapper, kafka,
                new ObjectMapper(), props, new SimpleMeterRegistry());

        lenient().when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private Payment payment(String status, boolean eventPublished) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setUserId(1L);
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        p.setEventPublished(eventPublished);
        p.setPaidAt(LocalDateTime.now());
        return p;
    }

    private WechatTransaction successTx(int total) {
        WechatTransaction tx = new WechatTransaction();
        tx.setAppid("wx-app");
        tx.setMchid("1900000001");
        tx.setOutTradeNo("PAY1");
        tx.setTransactionId("TX1");
        tx.setTradeState("SUCCESS");
        tx.setAmount(new WechatTransaction.Amount(total, "CNY"));
        return tx;
    }

    @Test
    @SuppressWarnings("unchecked")
    void settles_init_payment_and_publishes_event() {
        Payment init = payment("INIT", false);
        Payment after = payment("SUCCESS", false);
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(init, after);

        settlement.settle(successTx(9000));

        verify(paymentMapper).update(any(Payment.class), any());
        verify(kafka).send(eq("ticket.payment.succeeded"), eq("O1"), anyString());
        verify(paymentMapper, times(2)).update(any(Payment.class), any());
    }

    @Test
    void rejects_amount_mismatch() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", false));

        WechatPayException e = assertThrows(WechatPayException.class,
                () -> settlement.settle(successTx(1)));
        assertEquals(400, e.getHttpStatus());
        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void does_not_republish_when_event_already_published() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", true));

        settlement.settle(successTx(9000));

        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void kafka_failure_propagates_and_does_not_mark_published() {
        Payment init = payment("INIT", false);
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(init);
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("kafka down")));

        assertThrows(WechatPayException.class, () -> settlement.settle(successTx(9000)));

        // 只允许出现状态更新，不允许出现 event_published=true 的更新
        verify(paymentMapper, times(1)).update(any(Payment.class), any());
    }

    @Test
    void closed_payment_late_success_is_corrected() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("CLOSED", false));

        settlement.settle(successTx(9000));

        verify(paymentMapper, atLeastOnce()).update(any(Payment.class), any());
    }
}
```

- [ ] **步骤 6：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentSettlementServiceTest test`

预期：编译失败，`PaymentSettlementService` 不存在。

- [ ] **步骤 7：实现 PaymentSettlementService**

```java
package com.ticketcloud.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.PaymentSucceededEvent;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatAmounts;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Service
public class PaymentSettlementService {

    private static final Logger log = LoggerFactory.getLogger(PaymentSettlementService.class);
    private static final Set<String> TERMINAL_FAILURES =
            Set.of("CLOSED", "REVOKED", "PAYERROR");

    private final PaymentService paymentService;
    private final PaymentMapper paymentMapper;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final WechatPayProperties props;
    private final MeterRegistry meterRegistry;

    public PaymentSettlementService(PaymentService paymentService,
                                    PaymentMapper paymentMapper,
                                    KafkaTemplate<String, String> kafka,
                                    ObjectMapper objectMapper,
                                    WechatPayProperties props,
                                    MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.paymentMapper = paymentMapper;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    public void settle(WechatTransaction tx) {
        Payment payment = paymentService.findByPaymentNo(tx.getOutTradeNo());
        if (payment == null) {
            throw new WechatPayException(400, "PARAM_ERROR",
                    "支付单不存在: " + tx.getOutTradeNo());
        }
        if (!props.getAppId().equals(tx.getAppid())) {
            throw new WechatPayException(400, "PARAM_ERROR", "appid 不匹配");
        }
        if (!props.getMchId().equals(tx.getMchid())) {
            throw new WechatPayException(400, "PARAM_ERROR", "mchid 不匹配");
        }
        int expectedFen = WechatAmounts.toFen(payment.getAmount());
        int actualFen = tx.getAmount() == null ? -1 : tx.getAmount().getTotal();
        if (expectedFen != actualFen) {
            meterRegistry.counter("ticket.payment.notify", "result", "amount_mismatch").increment();
            throw new WechatPayException(400, "PARAM_ERROR", "支付金额不一致");
        }

        if ("SUCCESS".equals(tx.getTradeState())) {
            if (!"SUCCESS".equals(payment.getStatus())) {
                if ("CLOSED".equals(payment.getStatus()) || "FAILED".equals(payment.getStatus())) {
                    log.warn("迟到的支付成功，本地状态为 {}，以微信为准修正 paymentNo={}",
                            payment.getStatus(), payment.getPaymentNo());
                    meterRegistry.counter("ticket.payment.late_paid").increment();
                }
                Payment patch = new Payment();
                patch.setStatus("SUCCESS");
                patch.setTradeState("SUCCESS");
                patch.setTransactionId(tx.getTransactionId());
                patch.setPaidAt(LocalDateTime.now());
                paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                        .eq(Payment::getPaymentNo, tx.getOutTradeNo())
                        .ne(Payment::getStatus, "SUCCESS"));
            }
            publishIfNeeded(tx.getOutTradeNo());
        } else if (TERMINAL_FAILURES.contains(tx.getTradeState())) {
            paymentService.markClosed(tx.getOutTradeNo(), tx.getTradeState());
        }
    }

    private void publishIfNeeded(String paymentNo) {
        Payment current = paymentService.findByPaymentNo(paymentNo);
        if (current == null || Boolean.TRUE.equals(current.getEventPublished())) {
            return;
        }
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new PaymentSucceededEvent(
                    current.getPaymentNo(), current.getOrderNo(),
                    current.getUserId(), current.getAmount()));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "支付事件序列化失败", e);
        }
        try {
            kafka.send(PaymentService.TOPIC_PAYMENT_SUCCEEDED,
                    current.getOrderNo(), payload).get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "支付事件发送失败，请稍后重试", e);
        }
        Payment flag = new Payment();
        flag.setEventPublished(true);
        paymentMapper.update(flag, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo));
    }
}
```

- [ ] **步骤 8：先写回调控制器测试**

`PaymentNotifyControllerTest.java`：

```java
package com.ticketcloud.payment.controller;

import com.ticketcloud.payment.service.PaymentSettlementService;
import com.ticketcloud.payment.wechat.WechatPayCallbackVerifier;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentNotifyControllerTest {

    private final WechatPayCallbackVerifier verifier = mock(WechatPayCallbackVerifier.class);
    private final PaymentSettlementService settlement = mock(PaymentSettlementService.class);
    private final PaymentNotifyController controller =
            new PaymentNotifyController(verifier, settlement, new SimpleMeterRegistry());

    @Test
    void missing_signature_headers_returns_401() {
        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", null, null, null, null);

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(verifier);
    }

    @Test
    void verifier_failure_returns_its_status() {
        when(verifier.verify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new WechatPayException(400, "PARAM_ERROR", "金额不一致"));

        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", "sig", "123", "nonce", "serial");

        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void successful_notify_returns_success_body() {
        when(verifier.verify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(null);

        ResponseEntity<Map<String, String>> response =
                controller.notify("{}", "sig", "123", "nonce", "serial");

        assertEquals(200, response.getStatusCode().value());
        assertEquals("SUCCESS", response.getBody().get("code"));
    }
}
```

- [ ] **步骤 9：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentNotifyControllerTest test`

预期：编译失败，`PaymentNotifyController` 不存在。

- [ ] **步骤 10：实现 PaymentNotifyController**

```java
package com.ticketcloud.payment.controller;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.service.PaymentSettlementService;
import com.ticketcloud.payment.wechat.WechatPayCallbackVerifier;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payment")
public class PaymentNotifyController {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotifyController.class);

    private final WechatPayCallbackVerifier verifier;
    private final PaymentSettlementService settlementService;
    private final MeterRegistry meterRegistry;

    public PaymentNotifyController(WechatPayCallbackVerifier verifier,
                                   PaymentSettlementService settlementService,
                                   MeterRegistry meterRegistry) {
        this.verifier = verifier;
        this.settlementService = settlementService;
        this.meterRegistry = meterRegistry;
    }

    @PostMapping("/notify/wechat")
    public ResponseEntity<Map<String, String>> notify(
            @RequestBody String body,
            @RequestHeader(name = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(name = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(name = "Wechatpay-Serial", required = false) String serial) {
        if (signature == null || timestamp == null || nonce == null || serial == null) {
            return ResponseEntity.status(401)
                    .body(Map.of("code", "FAIL", "message", "缺少签名头"));
        }
        try {
            WechatTransaction tx = verifier.verify(body, signature, timestamp, nonce, serial);
            if (tx != null) {
                settlementService.settle(tx);
            }
            meterRegistry.counter("ticket.payment.notify", "result", "success").increment();
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "成功"));
        } catch (WechatPayException e) {
            log.warn("微信回调处理失败 code={} message={}", e.getCode(), e.getMessage());
            meterRegistry.counter("ticket.payment.notify", "result", "failed").increment();
            return ResponseEntity.status(e.getHttpStatus())
                    .body(Map.of("code", "FAIL", "message", e.getMessage()));
        } catch (Exception e) {
            log.error("微信回调处理异常", e);
            meterRegistry.counter("ticket.payment.notify", "result", "error").increment();
            return ResponseEntity.status(500)
                    .body(Map.of("code", "FAIL", "message", "系统繁忙"));
        }
    }
}
```

- [ ] **步骤 11：运行三个测试类确认通过**

运行：

```bash
mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=WechatPayCallbackVerifierTest,PaymentSettlementServiceTest,PaymentNotifyControllerTest test
```

预期：全部 PASS。

- [ ] **步骤 12：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/dto/wechat/WechatNotifyRequest.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/WechatPayCallbackVerifier.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentSettlementService.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/controller/PaymentNotifyController.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/WechatPayCallbackVerifierTest.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentSettlementServiceTest.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/controller/PaymentNotifyControllerTest.java
git commit -m "feat: handle wechat pay notify with signature and idempotency"
```

---

## 任务 10：模拟微信网关与模拟扫码支付

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/mock/MockWechatPayController.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/mock/MockPayService.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/mock/MockWechatPayNotifier.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/mock/MockPayController.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/mock/MockWechatPayControllerTest.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/mock/MockPayServiceTest.java`

- [ ] **步骤 1：先写模拟网关测试**

`MockWechatPayControllerTest.java`：

```java
package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MockWechatPayControllerTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private WechatPayProperties props;
    private WechatKeyManager keys;
    private PaymentService paymentService;
    private MockWechatPayController controller;
    private KeyPair merchant;
    private KeyPair platform;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        merchant = generator.generateKeyPair();
        platform = generator.generateKeyPair();

        props = new WechatPayProperties();
        props.setMode("mock");
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");

        keys = mock(WechatKeyManager.class);
        when(keys.merchantPublicKey()).thenReturn(merchant.getPublic());
        when(keys.platformPrivateKey()).thenReturn(platform.getPrivate());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        paymentService = mock(PaymentService.class);
        controller = new MockWechatPayController(props, signer, keys, objectMapper, paymentService);
    }

    private Payment payment(String status) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        return p;
    }

    private MockHttpServletRequest request(String method, String uri, String body) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRemoteAddr("127.0.0.1");
        request.setContentType("application/json");
        request.setContent(body.getBytes());
        request.addHeader("Authorization", signer.authorization(
                method, uri, body, "1900000001", "M-SERIAL", merchant.getPrivate()));
        return request;
    }

    @Test
    void native_prepay_returns_code_url() throws Exception {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT"));
        String body = "{\"out_trade_no\":\"PAY1\",\"amount\":{\"total\":9000,\"currency\":\"CNY\"}}";
        MockHttpServletRequest request = request("POST", "/mock/wechatpay/v3/pay/transactions/native", body);

        ResponseEntity<String> response = controller.nativePrepay(request, body);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("weixin://wxpay/bizpayurl?pr=MOCKPAY1"));
    }

    @Test
    void query_maps_init_to_notpay() throws Exception {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT"));
        String uri = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRemoteAddr("127.0.0.1");
        request.setQueryString("mchid=1900000001");
        request.addHeader("Authorization", signer.authorization(
                "GET", uri + "?mchid=1900000001", "", "1900000001", "M-SERIAL", merchant.getPrivate()));

        ResponseEntity<String> response = controller.query(request, "PAY1", "1900000001");

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("\"trade_state\":\"NOTPAY\""));
    }

    @Test
    void close_on_paid_order_returns_orderpaid() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS"));
        String uri = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1/close";
        String body = "{\"mchid\":\"1900000001\"}";
        MockHttpServletRequest request = request("POST", uri, body);

        ResponseEntity<String> response = controller.close(request, "PAY1", body);

        assertEquals(400, response.getStatusCode().value());
        assertTrue(response.getBody().contains("ORDERPAID"));
        verify(paymentService, never()).markClosed(anyString(), anyString());
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MockWechatPayControllerTest test`

预期：编译失败，`MockWechatPayController` 不存在。

- [ ] **步骤 3：实现 MockWechatPayController**

```java
package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequestMapping("/mock/wechatpay/v3/pay/transactions")
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockWechatPayController {

    private final WechatPayProperties props;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;
    private final PaymentService paymentService;

    public MockWechatPayController(WechatPayProperties props,
                                   WechatPaySigner signer,
                                   WechatKeyManager keys,
                                   ObjectMapper objectMapper,
                                   PaymentService paymentService) {
        this.props = props;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
        this.paymentService = paymentService;
    }

    @PostMapping("/native")
    public ResponseEntity<String> nativePrepay(HttpServletRequest request, @RequestBody String body) {
        return execute(request, body, () -> {
            NativePrepayRequest prepay = read(body, NativePrepayRequest.class);
            Payment payment = paymentService.findByPaymentNo(prepay.getOutTradeNo());
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            if (prepay.getAmount() == null
                    || prepay.getAmount().getTotal() != WechatAmounts.toFen(payment.getAmount())) {
                return signed(400, error("PARAM_ERROR", "金额不一致"));
            }
            return signed(200, json(Map.of(
                    "code_url", "weixin://wxpay/bizpayurl?pr=MOCK" + prepay.getOutTradeNo())));
        });
    }

    @GetMapping("/out-trade-no/{outTradeNo}")
    public ResponseEntity<String> query(HttpServletRequest request,
                                        @PathVariable String outTradeNo,
                                        @RequestParam String mchid) {
        return execute(request, "", () -> {
            if (!props.getMchId().equals(mchid)) {
                return signed(400, error("PARAM_ERROR", "mchid 不匹配"));
            }
            Payment payment = paymentService.findByPaymentNo(outTradeNo);
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            WechatTransaction tx = new WechatTransaction();
            tx.setAppid(props.getAppId());
            tx.setMchid(props.getMchId());
            tx.setOutTradeNo(payment.getPaymentNo());
            tx.setTransactionId("MOCK" + payment.getPaymentNo());
            tx.setTradeType("NATIVE");
            tx.setTradeState(mapTradeState(payment));
            tx.setAmount(new WechatTransaction.Amount(
                    WechatAmounts.toFen(payment.getAmount()), "CNY"));
            tx.setSuccessTime(payment.getPaidAt() == null ? null : payment.getPaidAt().toString());
            return signed(200, json(tx));
        });
    }

    @PostMapping("/out-trade-no/{outTradeNo}/close")
    public ResponseEntity<String> close(HttpServletRequest request,
                                        @PathVariable String outTradeNo,
                                        @RequestBody(required = false) String body) {
        return execute(request, body == null ? "" : body, () -> {
            Payment payment = paymentService.findByPaymentNo(outTradeNo);
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            if ("SUCCESS".equals(payment.getStatus())) {
                return signed(400, error("ORDERPAID", "订单已支付"));
            }
            paymentService.markClosed(outTradeNo, "CLOSED");
            return signed(204, "");
        });
    }

    private ResponseEntity<String> execute(HttpServletRequest request, String body,
                                           Supplier<ResponseEntity<String>> action) {
        try {
            if (!isLoopback(request.getRemoteAddr())) {
                return signed(403, error("FORBIDDEN", "mock 网关只允许本机访问"));
            }
            String path = request.getRequestURI()
                    + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
            signer.verifyRequest(request.getHeader("Authorization"), request.getMethod(),
                    path, body, props.getMchId(), keys.merchantPublicKey());
            return action.get();
        } catch (WechatPayException e) {
            return signed(e.getHttpStatus(), error(e.getCode(), e.getMessage()));
        } catch (Exception e) {
            return signed(500, error("SYSTEM_ERROR", "mock 网关处理失败"));
        }
    }

    private boolean isLoopback(String remoteAddr) {
        return "127.0.0.1".equals(remoteAddr)
                || "::1".equals(remoteAddr)
                || "0:0:0:0:0:0:0:1".equals(remoteAddr);
    }

    private ResponseEntity<String> signed(int status, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        signer.signResponseHeaders(headers, body, keys.platformSerial(), keys.platformPrivateKey());
        return ResponseEntity.status(status).headers(headers).body(body);
    }

    /**
     * 优先相信 trade_state：手工演练主动查单时，可以直接把本地 trade_state
     * 改成 SUCCESS 而保留 status=INIT，模拟「微信侧已支付、本地还没收到回调」。
     */
    private String mapTradeState(Payment payment) {
        if ("SUCCESS".equals(payment.getTradeState())) {
            return "SUCCESS";
        }
        return switch (payment.getStatus()) {
            case "SUCCESS" -> "SUCCESS";
            case "CLOSED" -> "CLOSED";
            case "FAILED" -> "PAYERROR";
            default -> "NOTPAY";
        };
    }

    private String error(String code, String message) {
        return json(Map.of("code", code, "message", message));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "序列化失败", e);
        }
    }

    private <T> T read(String body, Class<T> type) {
        try {
            return objectMapper.readValue(body, type);
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "请求解析失败", e);
        }
    }
}
```

- [ ] **步骤 4：运行模拟网关测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MockWechatPayControllerTest test`

预期：PASS。

- [ ] **步骤 5：先写模拟支付测试**

`MockPayServiceTest.java`：

```java
package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MockPayServiceTest {

    private PaymentService paymentService;
    private MockWechatPayNotifier notifier;
    private MockPayService service;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        notifier = mock(MockWechatPayNotifier.class);
        WechatPayProperties props = new WechatPayProperties();
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        service = new MockPayService(paymentService, notifier, props);
    }

    private Payment payment(String status, Long userId) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setUserId(userId);
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        return p;
    }

    @Test
    void simulate_builds_success_transaction_and_notifies() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", 1L));

        service.simulate(1L, "PAY1");

        ArgumentCaptor<WechatTransaction> captor = ArgumentCaptor.forClass(WechatTransaction.class);
        verify(notifier).notify(captor.capture());
        WechatTransaction tx = captor.getValue();
        assertEquals("PAY1", tx.getOutTradeNo());
        assertEquals("SUCCESS", tx.getTradeState());
        assertEquals(9000, tx.getAmount().getTotal());
        assertEquals("wx-app", tx.getAppid());
    }

    @Test
    void rejects_other_users_payment() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", 2L));

        assertThrows(BusinessException.class, () -> service.simulate(1L, "PAY1"));
        verify(notifier, never()).notify(any());
    }

    @Test
    void rejects_non_init_payment() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", 1L));

        assertThrows(BusinessException.class, () -> service.simulate(1L, "PAY1"));
    }
}
```

- [ ] **步骤 6：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MockPayServiceTest test`

预期：编译失败，`MockPayService` / `MockWechatPayNotifier` 不存在。

- [ ] **步骤 7：实现 MockWechatPayNotifier**

```java
package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.wechat.WechatKeyManager;
import com.ticketcloud.payment.wechat.WechatPayCrypto;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import com.ticketcloud.payment.wechat.WechatPaySigner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockWechatPayNotifier {

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public MockWechatPayNotifier(WechatPayProperties props,
                                 WechatPayCrypto crypto,
                                 WechatPaySigner signer,
                                 WechatKeyManager keys,
                                 ObjectMapper objectMapper,
                                 RestClient.Builder builder) {
        this.props = props;
        this.crypto = crypto;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
        this.restClient = builder.build();
    }

    public void notify(WechatTransaction transaction) {
        try {
            String nonce = nonce();
            String ciphertext = crypto.encrypt(objectMapper.writeValueAsString(transaction),
                    props.getApiV3Key(), "transaction", nonce);
            WechatNotifyRequest request = new WechatNotifyRequest();
            request.setId("MOCK-" + UUID.randomUUID());
            request.setEventType("TRANSACTION.SUCCESS");
            request.setResourceType("encrypt-resource");
            request.setResource(new WechatNotifyRequest.Resource(
                    "transaction", "AEAD_AES_256_GCM", ciphertext, "transaction", nonce));
            String body = objectMapper.writeValueAsString(request);

            String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
            String headerNonce = nonce();
            String signature = crypto.sign(timestamp + "\n" + headerNonce + "\n" + body + "\n",
                    keys.platformPrivateKey());

            var response = restClient.post()
                    .uri(props.getNotifyUrl())
                    .header("Content-Type", "application/json")
                    .header("Wechatpay-Signature", signature)
                    .header("Wechatpay-Timestamp", timestamp)
                    .header("Wechatpay-Nonce", headerNonce)
                    .header("Wechatpay-Serial", keys.platformSerial())
                    .body(body)
                    .retrieve()
                    .toEntity(String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "模拟回调失败: HTTP " + response.getStatusCode().value());
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "模拟回调发送失败");
        }
    }

    private String nonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
```

- [ ] **步骤 8：实现 MockPayService**

```java
package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatAmounts;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Service
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockPayService {

    private final PaymentService paymentService;
    private final MockWechatPayNotifier notifier;
    private final WechatPayProperties props;

    public MockPayService(PaymentService paymentService,
                          MockWechatPayNotifier notifier,
                          WechatPayProperties props) {
        this.paymentService = paymentService;
        this.notifier = notifier;
        this.props = props;
    }

    public void simulate(Long userId, String paymentNo) {
        Payment payment = paymentService.findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if (!payment.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作该支付单");
        }
        if (!"INIT".equals(payment.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "支付单状态不是 INIT，当前为 " + payment.getStatus());
        }

        WechatTransaction tx = new WechatTransaction();
        tx.setAppid(props.getAppId());
        tx.setMchid(props.getMchId());
        tx.setOutTradeNo(payment.getPaymentNo());
        tx.setTransactionId("MOCKTX" + payment.getPaymentNo());
        tx.setTradeType("NATIVE");
        tx.setTradeState("SUCCESS");
        tx.setSuccessTime(LocalDateTime.now().withNano(0)
                .atZone(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        tx.setAmount(new WechatTransaction.Amount(
                WechatAmounts.toFen(payment.getAmount()), "CNY"));
        tx.setPayer(new WechatTransaction.Payer("mock-openid"));

        notifier.notify(tx);
    }
}
```

- [ ] **步骤 9：实现 MockPayController**

```java
package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payment/mock")
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockPayController {

    private final MockPayService mockPayService;

    public MockPayController(MockPayService mockPayService) {
        this.mockPayService = mockPayService;
    }

    @PostMapping("/{paymentNo}/pay")
    public Result<Void> pay(@PathVariable String paymentNo, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        mockPayService.simulate(userId, paymentNo);
        return Result.success();
    }
}
```

- [ ] **步骤 10：运行模拟支付测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MockPayServiceTest test`

预期：PASS。

- [ ] **步骤 11：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/wechat/mock \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/wechat/mock
git commit -m "feat: add mock wechat pay gateway"
```

---

## 任务 11：主动查单任务

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentReconcileJob.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentReconcileJobTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.service;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentReconcileJobTest {

    private PaymentService paymentService;
    private WechatPayClient client;
    private PaymentSettlementService settlement;
    private PaymentReconcileJob job;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        client = mock(WechatPayClient.class);
        settlement = mock(PaymentSettlementService.class);
        job = new PaymentReconcileJob(paymentService, client, settlement, new SimpleMeterRegistry());
    }

    private Payment payment(String no) {
        Payment p = new Payment();
        p.setPaymentNo(no);
        p.setAmount(new BigDecimal("90.00"));
        return p;
    }

    private WechatTransaction tx(String no, String state) {
        WechatTransaction tx = new WechatTransaction();
        tx.setOutTradeNo(no);
        tx.setTradeState(state);
        return tx;
    }

    @Test
    void success_is_settled_and_closed_is_marked() {
        when(paymentService.findReconcileCandidates(50))
                .thenReturn(List.of(payment("P1"), payment("P2")));
        when(client.queryByOutTradeNo("P1")).thenReturn(tx("P1", "SUCCESS"));
        when(client.queryByOutTradeNo("P2")).thenReturn(tx("P2", "CLOSED"));

        job.reconcile();

        verify(settlement).settle(any());
        verify(paymentService).markClosed("P2", "CLOSED");
    }

    @Test
    void one_failure_does_not_stop_the_batch() {
        when(paymentService.findReconcileCandidates(50))
                .thenReturn(List.of(payment("P1"), payment("P2")));
        when(client.queryByOutTradeNo("P1")).thenThrow(new RuntimeException("boom"));
        when(client.queryByOutTradeNo("P2")).thenReturn(tx("P2", "SUCCESS"));

        job.reconcile();

        verify(settlement).settle(argThat(t -> "P2".equals(t.getOutTradeNo())));
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentReconcileJobTest test`

预期：编译失败，`PaymentReconcileJob` 不存在。

- [ ] **步骤 3：实现 PaymentReconcileJob**

```java
package com.ticketcloud.payment.service;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class PaymentReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileJob.class);
    private static final Set<String> TERMINAL_FAILURES =
            Set.of("CLOSED", "REVOKED", "PAYERROR");

    private final PaymentService paymentService;
    private final WechatPayClient wechatPayClient;
    private final PaymentSettlementService settlementService;
    private final MeterRegistry meterRegistry;

    public PaymentReconcileJob(PaymentService paymentService,
                               WechatPayClient wechatPayClient,
                               PaymentSettlementService settlementService,
                               MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.wechatPayClient = wechatPayClient;
        this.settlementService = settlementService;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${ticket.wechatpay.reconcile-interval-ms:30000}")
    public void reconcile() {
        List<Payment> candidates = paymentService.findReconcileCandidates(50);
        for (Payment payment : candidates) {
            try {
                reconcileOne(payment);
            } catch (Exception e) {
                log.warn("主动查单失败 paymentNo={}", payment.getPaymentNo(), e);
                meterRegistry.counter("ticket.payment.reconcile", "result", "error").increment();
            }
        }
    }

    void reconcileOne(Payment payment) {
        WechatTransaction tx = wechatPayClient.queryByOutTradeNo(payment.getPaymentNo());
        if (tx == null) {
            return;
        }
        if ("SUCCESS".equals(tx.getTradeState())) {
            settlementService.settle(tx);
            meterRegistry.counter("ticket.payment.reconcile", "result", "settled").increment();
        } else if (TERMINAL_FAILURES.contains(tx.getTradeState())) {
            paymentService.markClosed(payment.getPaymentNo(), tx.getTradeState());
            meterRegistry.counter("ticket.payment.reconcile", "result", "closed").increment();
        }
    }
}
```

- [ ] **步骤 4：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentReconcileJobTest test`

预期：PASS。

- [ ] **步骤 5：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/service/PaymentReconcileJob.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentReconcileJobTest.java
git commit -m "feat: add payment reconcile job"
```

---

## 任务 12：订单取消时关闭微信支付单

**文件：**
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/config/KafkaConsumerConfig.java`
- 修改：`ticket-payment-service/src/main/java/com/ticketcloud/payment/config/KafkaTopicConfig.java`
- 创建：`ticket-payment-service/src/main/java/com/ticketcloud/payment/consumer/OrderCancelledConsumer.java`
- 创建：`ticket-payment-service/src/test/java/com/ticketcloud/payment/consumer/OrderCancelledConsumerTest.java`

- [ ] **步骤 1：先写失败测试**

```java
package com.ticketcloud.payment.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class OrderCancelledConsumerTest {

    private PaymentService paymentService;
    private WechatPayClient client;
    private Acknowledgment ack;
    private OrderCancelledConsumer consumer;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        client = mock(WechatPayClient.class);
        ack = mock(Acknowledgment.class);
        consumer = new OrderCancelledConsumer(paymentService, client,
                new ObjectMapper(), new SimpleMeterRegistry());
    }

    private Payment payment() {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setAmount(new BigDecimal("90.00"));
        return p;
    }

    @Test
    void closes_active_payment() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(client).close("PAY1");
        verify(paymentService).markClosed("PAY1", "CLOSED");
        verify(ack).acknowledge();
    }

    @Test
    void no_active_payment_is_acked_without_close() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(null);

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(client, never()).close(anyString());
        verify(ack).acknowledge();
    }

    @Test
    void order_already_paid_is_acked_without_retry() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());
        doThrow(new WechatPayException(400, "ORDERPAID", "订单已支付"))
                .when(client).close("PAY1");

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(paymentService, never()).markClosed(anyString(), anyString());
        verify(ack).acknowledge();
    }

    @Test
    void other_errors_are_rethrown() {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());
        doThrow(new WechatPayException(500, "SYSTEM_ERROR", "微信不可用"))
                .when(client).close("PAY1");

        assertThrows(WechatPayException.class,
                () -> consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack));
        verify(ack, never()).acknowledge();
    }
}
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=OrderCancelledConsumerTest test`

预期：编译失败，`OrderCancelledConsumer` 不存在。

- [ ] **步骤 3：实现 KafkaConsumerConfig**

```java
package com.ticketcloud.payment.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaConsumerConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition()));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
    }
}
```

- [ ] **步骤 4：在 KafkaTopicConfig 中声明 order.cancelled 与 DLT**

在 `KafkaTopicConfig` 中增加：

```java
    @Bean
    public NewTopic orderCancelledTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.retention-ms:604800000}") long retentionMs) {
        return build("ticket.order.cancelled", partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic orderCancelledDltTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.dlt-retention-ms:2592000000}") long retentionMs) {
        return build("ticket.order.cancelled.DLT", partitions, replicas, retentionMs);
    }
```

- [ ] **步骤 5：实现 OrderCancelledConsumer**

```java
package com.ticketcloud.payment.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class OrderCancelledConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderCancelledConsumer.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final PaymentService paymentService;
    private final WechatPayClient wechatPayClient;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public OrderCancelledConsumer(PaymentService paymentService,
                                  WechatPayClient wechatPayClient,
                                  ObjectMapper objectMapper,
                                  MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.wechatPayClient = wechatPayClient;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @KafkaListener(topics = "ticket.order.cancelled")
    public void onOrderCancelled(String payload, Acknowledgment ack) throws Exception {
        Map<String, Object> event = objectMapper.readValue(payload, MAP_TYPE);
        String orderNo = String.valueOf(event.get("orderNo"));
        Payment payment = paymentService.findActiveInit(orderNo);
        if (payment == null) {
            ack.acknowledge();
            return;
        }

        try {
            wechatPayClient.close(payment.getPaymentNo());
            paymentService.markClosed(payment.getPaymentNo(), "CLOSED");
            meterRegistry.counter("ticket.payment.close", "result", "success").increment();
            log.info("已关闭微信支付单 orderNo={} paymentNo={}", orderNo, payment.getPaymentNo());
        } catch (WechatPayException e) {
            if ("ORDERPAID".equals(e.getCode())) {
                log.warn("关单时发现已支付，等待回调/查单处理 orderNo={} paymentNo={}",
                        orderNo, payment.getPaymentNo());
                meterRegistry.counter("ticket.payment.close", "result", "order_paid").increment();
                ack.acknowledge();
                return;
            }
            throw e;
        }
        ack.acknowledge();
    }
}
```

- [ ] **步骤 6：运行测试确认通过**

运行：`mvn -pl ticket-payment-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=OrderCancelledConsumerTest test`

预期：PASS。

- [ ] **步骤 7：提交检查点**

```bash
git add ticket-payment-service/src/main/java/com/ticketcloud/payment/config/KafkaConsumerConfig.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/config/KafkaTopicConfig.java \
        ticket-payment-service/src/main/java/com/ticketcloud/payment/consumer/OrderCancelledConsumer.java \
        ticket-payment-service/src/test/java/com/ticketcloud/payment/consumer/OrderCancelledConsumerTest.java
git commit -m "feat: close wechat order on order cancellation"
```

---

## 任务 13：网关放行微信回调

**文件：**
- 修改：`ticket-gateway/src/main/java/com/ticketcloud/gateway/filter/JwtAuthFilter.java:34-44`
- 修改：`ticket-gateway/src/test/java/com/ticketcloud/gateway/filter/JwtAuthFilterTest.java`

- [ ] **步骤 1：先加失败测试**

在 `JwtAuthFilterTest` 中增加：

```java
    @Test
    void wechat_notify_path_passes_without_token() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/payment/notify/wechat"));
        when(chain.filter(any())).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        verify(chain).filter(any());
        assertNull(exchange.getResponse().getStatusCode());
    }
```

- [ ] **步骤 2：运行测试确认失败**

运行：`mvn -pl ticket-gateway -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=JwtAuthFilterTest#wechat_notify_path_passes_without_token test`

预期：FAIL（返回 401）。

- [ ] **步骤 3：修改白名单**

在 `PUBLIC_PREFIXES` 中加入：

```java
            // 微信支付回调。微信没有 JWT，只能靠报文签名校验。
            // mock 模式的模拟回调也走这个入口。
            "/api/payment/notify/",
```

- [ ] **步骤 4：运行测试确认通过**

运行：`mvn -pl ticket-gateway -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=JwtAuthFilterTest test`

预期：全部 PASS。

- [ ] **步骤 5：提交检查点**

```bash
git add ticket-gateway/src/main/java/com/ticketcloud/gateway/filter/JwtAuthFilter.java \
        ticket-gateway/src/test/java/com/ticketcloud/gateway/filter/JwtAuthFilterTest.java
git commit -m "feat: allow wechat pay notify through gateway"
```

---

## 任务 14：前端二维码支付

**文件：**
- 修改：`frontend/package.json`
- 修改：`frontend/src/types/api.ts`
- 修改：`frontend/src/api/payment.ts`
- 修改：`frontend/src/views/order/PaymentView.vue`

- [ ] **步骤 1：安装二维码依赖**

运行：

```bash
cd frontend
npm install qrcode@1.5.4
npm install -D @types/qrcode@1.5.6
```

预期：`package.json` 增加 `qrcode` 和 `@types/qrcode`。

- [ ] **步骤 2：增加前端类型**

在 `frontend/src/types/api.ts` 中把 `PayRequest` 替换为：

```ts
export interface PayRequest {
  orderNo: string
  channel?: string
}

export interface PrepayResult {
  paymentNo: string
  codeUrl: string
  expiresAt: string
  mock: boolean
}

export interface PaymentStatus {
  paymentNo: string
  orderNo: string
  status: string
  tradeState: string
  paidAt: string | null
}
```

- [ ] **步骤 3：替换支付 API**

把 `frontend/src/api/payment.ts` 改为：

```ts
import { http } from './request'
import type { PaymentStatus, PrepayResult } from '@/types/api'

/**
 * 获取微信 Native 支付二维码。
 *
 * 返回成功只代表支付单已创建；订单变成 PAID 需要等待微信回调，
 * 调用方必须轮询订单详情确认。
 */
export function prepay(payload: { orderNo: string }): Promise<PrepayResult> {
  return http.post<PrepayResult>('/payment/prepay', payload, { timeout: 20_000 })
}

export function getPayment(paymentNo: string): Promise<PaymentStatus> {
  return http.get<PaymentStatus>(`/payment/${encodeURIComponent(paymentNo)}`, {
    silent: true,
  })
}

/** 仅 mock 模式可用：模拟用户扫码付款。 */
export function simulatePay(paymentNo: string): Promise<void> {
  return http.post<void>(
    `/payment/mock/${encodeURIComponent(paymentNo)}/pay`,
    {},
    { timeout: 20_000 },
  )
}
```

- [ ] **步骤 4：改造 PaymentView 的脚本**

在 `PaymentView.vue` 的 `<script setup>` 中：

1. 增加导入：

```ts
import QRCode from 'qrcode'
import { prepay, simulatePay } from '@/api/payment'
import type { PrepayResult } from '@/types/api'
```

2. 删除原来的 `import { payOrder } from '@/api/payment'`，并把 `import { ElMessage, ElMessageBox } from 'element-plus'` 改成：

```ts
import { ElMessage } from 'element-plus'
```

3. 删除不再使用的 `const paying = ref(false)`。

4. 在 `const confirming = ref(false)` 附近增加状态：

```ts
const prepayResult = ref<PrepayResult | null>(null)
const qrDataUrl = ref('')
const prepayLoading = ref(false)
const mockPaying = ref(false)
```

5. 用下面的函数整体替换原来的 `pay()`：

```ts
async function startPrepay(): Promise<void> {
  if (!order.value || order.value.status !== 'PENDING_PAYMENT') return
  if (expired.value || prepayLoading.value || confirming.value) return

  prepayLoading.value = true
  try {
    const result = await prepay({ orderNo: orderNo.value })
    prepayResult.value = result
    qrDataUrl.value = await QRCode.toDataURL(result.codeUrl, {
      width: 240,
      margin: 1,
    })
    startPolling(false)
  } catch {
    await loadOrder(true).catch(() => undefined)
  } finally {
    prepayLoading.value = false
  }
}

async function simulateMockPay(): Promise<void> {
  if (!prepayResult.value || mockPaying.value) return

  mockPaying.value = true
  try {
    await simulatePay(prepayResult.value.paymentNo)
    ElMessage.success('模拟支付已提交，正在确认结果…')
    startPolling(true)
  } finally {
    mockPaying.value = false
  }
}
```

6. 用下面的完整实现替换 `startPolling`。扫码二维码会展示很久，不能沿用原来 15 秒后停止的轮询：

```ts
function startPolling(confirm = true): void {
  stopPolling()
  // 等待扫码时传 false，避免一进支付页就显示“正在确认支付结果”
  confirming.value = confirm
  pollCount = 0
  failCount = 0

  const tick = async (): Promise<void> => {
    pollCount += 1

    try {
      const latest = await getOrder(orderNo.value, true)
      failCount = 0
      order.value = latest

      // PAID_UNSETTLED 是支付已到账、扣款还没完成的中间态，继续轮询等它变 PAID。
      if (
        latest.status !== 'PENDING_PAYMENT' &&
        latest.status !== 'PAID_UNSETTLED'
      ) {
        confirming.value = false
        if (latest.status === 'PAID') ElMessage.success('支付成功')
        return
      }
    } catch {
      failCount += 1
      if (failCount >= 3) {
        confirming.value = false
        ElMessage.warning('支付结果确认失败，请刷新页面查看')
        return
      }
    }

    // 450 次 × 2 秒 = 15 分钟，与订单过期时间对齐
    if (pollCount >= 450) {
      confirming.value = false
      ElMessage.info('支付结果确认中，请稍后刷新')
      return
    }

    pollTimer = window.setTimeout(() => void tick(), 2000)
  }

  pollTimer = window.setTimeout(() => void tick(), 2000)
}
```

7. 修改 `onExpire()`，清空二维码状态：

```ts
function onExpire(): void {
  if (order.value?.status !== 'PENDING_PAYMENT') return
  expired.value = true
  prepayResult.value = null
  qrDataUrl.value = ''
  stopPolling()
  confirming.value = false
  window.setTimeout(() => {
    void loadOrder(true).catch(() => undefined)
  }, 3000)
}
```

- [ ] **步骤 5：替换 PaymentView 的支付区块模板**

把 `<div v-if="order.status === 'PENDING_PAYMENT'" class="pending-block">` 整块替换为：

```html
        <div v-if="order.status === 'PENDING_PAYMENT'" class="pending-block">
          <div v-if="!expired" class="countdown-line">
            <span>剩余支付时间</span>
            <CountdownTimer
              :expire-at="order.expireAt"
              prefix=""
              @expire="onExpire"
            />
          </div>
          <el-alert
            v-else
            title="订单已超时，系统正在关闭，请勿支付"
            type="info"
            :closable="false"
            show-icon
          />

          <template v-if="!expired">
            <div v-if="!prepayResult" class="prepay-start">
              <el-button
                type="primary"
                size="large"
                class="pay-button"
                :loading="prepayLoading"
                @click="startPrepay"
              >
                {{ prepayLoading ? '正在获取支付二维码…' : '获取支付二维码' }}
              </el-button>
              <p class="pay-note">使用微信扫码支付</p>
            </div>

            <div v-else class="qr-block">
              <img :src="qrDataUrl" alt="微信支付二维码" class="qr-image" />
              <p class="qr-tip">请使用微信扫一扫完成支付</p>
              <p class="pay-note">支付单号 {{ prepayResult?.paymentNo }}</p>

              <el-alert
                v-if="confirming"
                title="支付已完成，正在确认订单状态…"
                type="info"
                :closable="false"
                show-icon
              />

              <el-button
                v-if="prepayResult?.mock"
                type="success"
                :loading="mockPaying"
                :disabled="confirming"
                @click="simulateMockPay"
              >
                模拟扫码支付（本地调试）
              </el-button>
            </div>
          </template>
        </div>
```

- [ ] **步骤 6：补样式**

在 `<style scoped>` 末尾增加：

```css
.qr-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.qr-image {
  width: 240px;
  height: 240px;
  border: 1px solid var(--tc-line);
  border-radius: 12px;
  background: #fff;
  padding: 8px;
}

.qr-tip {
  font-size: 15px;
  color: var(--tc-ink-2);
}

.prepay-start {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}
```

- [ ] **步骤 7：类型检查与构建**

运行：

```bash
cd frontend
npm run typecheck
npm run build
```

预期：两条命令都成功，无 TypeScript 报错。

- [ ] **步骤 8：提交检查点**

```bash
git add frontend/package.json frontend/package-lock.json \
        frontend/src/types/api.ts frontend/src/api/payment.ts \
        frontend/src/views/order/PaymentView.vue
git commit -m "feat: add wechat qr code payment page"
```

---

## 任务 15：冒烟脚本、README 与端到端验收

**文件：**
- 修改：`scripts/smoke-test.sh:94-101`
- 修改：`README.md`
- 修改：`docs/演练手册.md`

- [ ] **步骤 1：改造冒烟脚本支付步骤**

把第 6 步替换为：

```bash
echo "== 6. 支付 =="
PREPAY=$(curl -s -X POST "$GATEWAY/api/payment/prepay" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d "{\"orderNo\":\"$ORDER_NO\"}")
PREPAY_CODE=$(echo "$PREPAY" | jget "d['code']")
[ "$PREPAY_CODE" = "200" ] || fail "获取支付二维码失败" "$PREPAY"
PAYMENT_NO=$(echo "$PREPAY" | jget "d['data']['paymentNo']")
echo "  paymentNo=$PAYMENT_NO"

PAY=$(curl -s -X POST "$GATEWAY/api/payment/mock/$PAYMENT_NO/pay" \
  -H "Authorization: Bearer $TOKEN")
PAY_CODE=$(echo "$PAY" | jget "d['code']")
[ "$PAY_CODE" = "200" ] || fail "模拟扫码支付失败" "$PAY"
echo "  已模拟扫码支付"
```

把第 7 步的固定 `sleep 2` 替换为轮询：

```bash
echo "== 7. 验证订单状态 =="
STATUS=""
for i in $(seq 1 10); do
  sleep 1
  ORDER=$(curl -s "$GATEWAY/api/order/$ORDER_NO" -H "Authorization: Bearer $TOKEN")
  STATUS=$(echo "$ORDER" | jget "d['data']['status']")
  [ "$STATUS" = "PAID" ] && break
done
[ "$STATUS" = "PAID" ] || fail "订单状态不是 PAID，而是 $STATUS" "$ORDER"
echo "  订单状态: $STATUS"
```

- [ ] **步骤 2：更新 README 支付说明**

在 README 的“快速开始”之后新增一节：

```markdown
## 微信支付（Native 扫码）

- 默认 `ticket.wechatpay.mode=mock`：支付服务内嵌模拟微信网关，
  页面展示真实二维码格式，点击“模拟扫码支付”会生成带签名和 AES-GCM 加密的回调，
  完整走一遍验签 → 解密 → 改单 → Kafka 事件。
- mock 密钥首次启动自动生成在 `logs/mock-wechatpay/`（宿主模式相对项目根目录；
  容器模式映射到 `ticket-payment-service/logs/mock-wechatpay/`），重启复用；
  这些文件只用于本地，不要提交。
- 切换真实微信：
  1. 准备商户号、AppID、APIv3 密钥、商户私钥、微信平台公钥。
  2. 设置 `ticket.wechatpay.mode=real`，配置
     `merchant-private-key-path`、`platform-public-key-path`、
     `merchant-serial-number`、`app-id`、`mch-id`。
  3. `notify-url` 必须是微信可访问的公网 HTTPS 地址。
  4. 调整 `base-url` 为 `https://api.mch.weixin.qq.com`（默认值）。
- 主动查单每 30 秒扫描超过 30 秒未支付的流水；订单取消事件会触发微信关单。
```

- [ ] **步骤 3：更新演练手册中过时的支付描述**

在 `docs/演练手册.md` 做四处替换：

1. 4.6 节的 Nacos 配置表：

```markdown
| `ticket-payment-service.yaml` | `ticket.wechatpay.mode` / `app-id` / `mch-id` |
```

2. 4.6 节“实测记录”里删除 `mock-success-rate` 两行，改为：

```markdown
| `ticket.wechatpay.mode` 改动 | 需要重启 payment-service，mock 网关的注册是启动期条件 |
```

3. 14.5 节“③ 支付成功是异步的”改为：

```markdown
**③ 支付成功是异步的**

`POST /api/payment/prepay` 返回 200 只代表支付单创建成功并拿到二维码。
支付页每 2 秒轮询 `GET /api/order/{orderNo}`，最多 15 分钟，
直到状态变成 `PAID`。mock 模式下点击“模拟扫码支付”会生成签名回调，
真实模式则由用户扫码后微信回调驱动。如果 Kafka 或 order-service 异常，
页面会停在“正在确认支付结果”。
```

4. 15.1 节生产化清单第 9 行改为：

```markdown
| 9 | `ticket.wechatpay.mode: mock` | 切换 `real`，配置真实商户号、证书、APIv3 密钥和公网 HTTPS 回调地址 |
```

5. 文末 Nacos 导入示例里的 `ticket-payment-service.yaml` 改为：

```yaml
# ticket-payment-service.yaml
ticket:
  wechatpay:
    mode: mock
    app-id: wx-mock-appid
    mch-id: "1900000001"
```

- [ ] **步骤 4：运行完整后端测试**

运行：`mvn -pl ticket-payment-service,ticket-gateway -am test`

预期：所有测试 PASS。

- [ ] **步骤 5：启动基础设施并重启支付服务**

运行：

```bash
./scripts/start-infra.sh
mvn -pl ticket-payment-service -am -q -DskipTests package
```

宿主模式重启（会重启全部服务）：

```bash
bash scripts/stop-services.sh
bash scripts/start-services.sh
```

容器模式重启：

```bash
./scripts/build-images.sh
./scripts/docker-up.sh
```

- [ ] **步骤 6：跑冒烟脚本**

运行：`bash scripts/smoke-test.sh`

预期：第 6 步打印 `paymentNo` 和“已模拟扫码支付”，第 7 步订单状态为 `PAID`。

- [ ] **步骤 7：验证查单兜底**

模拟“微信已支付、本地没收到回调”：

1. 正常下单并调用 `prepay` 拿到 `paymentNo`，此时订单是 `PENDING_PAYMENT`、payment 是 `INIT`。
2. 修改本地流水，让 mock 网关查单时返回 `SUCCESS`：
   ```bash
   docker exec -i tc-mysql mysql -uroot -proot -e \
     "UPDATE ticket_payment.payment SET status='INIT', trade_state='SUCCESS', event_published=0, created_at=DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE payment_no='<PAYMENT_NO>';"
   ```
3. 等待 30–60 秒，确认：
   - 订单状态变成 `PAID`；
   - `payment.status='SUCCESS'` 且 `event_published=1`；
   - payment-service 日志出现查单结算记录。
   ```bash
   docker exec -i tc-mysql mysql -uroot -proot -e \
     "SELECT payment_no,status,trade_state,event_published FROM ticket_payment.payment WHERE payment_no='<PAYMENT_NO>';"
   ```

- [ ] **步骤 8：验证超时关单**

1. 新建一个订单但不支付。
2. 等待订单超时（默认 15 分钟）或临时把 `ticket.order.timeout-minutes` 调小。
3. 查看 payment-service 日志：出现“已关闭微信支付单”。
4. 数据库确认该 `payment_no` 的 `status='CLOSED'`、`trade_state='CLOSED'`。

- [ ] **步骤 9：提交检查点**

```bash
git add scripts/smoke-test.sh README.md docs/演练手册.md
git commit -m "docs: document wechat mock payment flow"
```

---

## 计划自检

- 规格覆盖：
  - Native 扫码下单 → 任务 7/8
  - 二维码前端 → 任务 14
  - 回调验签/解密/幂等/金额校验 → 任务 9
  - 主动查单 → 任务 11
  - 超时关单同步 → 任务 12
  - mock 网关与模拟支付 → 任务 10
  - mock/real 配置切换 → 任务 2/5
  - 网关放行 → 任务 13
  - SQL 迁移 → 任务 1
  - 冒烟/文档 → 任务 15
  - 测试与验收 → 各任务测试 + 任务 15
- 类型一致性：`WechatTransaction`、`NativePrepayRequest`、`PrepayResponse`、`PaymentStatusResponse` 在定义任务与使用任务中字段一致；`PaymentService.prepay/findByPaymentNo/findActiveInit/findReconcileCandidates/markClosed` 与调用方一致。
- 占位符扫描：无 TODO / 待定 / “类似任务 N”。
