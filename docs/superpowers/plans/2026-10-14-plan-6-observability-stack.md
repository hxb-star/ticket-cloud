# ticket_cloud 计划 6：可观测栈（ELK + Prometheus + Grafana + AlertManager）实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:executing-plans 逐任务实现此计划。
> 步骤使用复选框（`- [x]`）语法来跟踪进度。

**目标：** 把三根支柱真正接起来——
① 日志：服务 JSON 日志 → Filebeat → Kafka → Logstash → Elasticsearch → Kibana；
② 指标：7 个服务的 `/actuator/prometheus` → Prometheus → Grafana；
③ 告警：Prometheus 规则 → AlertManager → webhook 打到 notification-service。
最后用同一个 traceId 把日志、指标、链路串起来。

**架构：**

```
                       ┌──────────── Kibana :5601 ───────────┐
                       │                                     │
   7 services ──JSON──> Filebeat ──Kafka(ticket.logs)──> Logstash ──> Elasticsearch :9200
       │                                                                    ▲
       │ /actuator/prometheus                                               │
       ▼                                                                    │
   Prometheus :9090 ──rules──> AlertManager :9093 ──webhook──> Gateway :8080 /api/alert/webhook
       │                                                                    │
       └──> Grafana :3000                                          notification-service
```

**技术栈：** Spring Boot Actuator + Micrometer 1.15.12（`micrometer-registry-prometheus` 由 Boot BOM 管理）/
Prometheus 3.x / Grafana / AlertManager / Elasticsearch 8.x / Logstash 8.x / Filebeat 8.x

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

**前置：**
- 计划 1–5 已完成（7 个服务都在跑，且都已引入 `spring-boot-starter-actuator`）
- Docker Desktop 运行中，核心中间件 7 个容器 Up
- 服务启动方式：从 `ticket_cloud` 根目录 `java -jar ticket-<service>/target/*.jar`
  → 日志写在 `ticket_cloud/logs/*.json`

---

## 已核实的事实

| 事实 | 结论 |
|---|---|
| `micrometer-registry-prometheus` 版本 | 由 Boot 3.5.16 的 `micrometer-bom` 管理 = **1.15.12**，不写版本号 |
| actuator 依赖 | 计划 5 已加进全部 7 个服务 |
| 指标端点默认状态 | **未暴露**。默认只暴露 `health`，必须配 `management.endpoints.web.exposure.include` |
| actuator 路径 | `/actuator/prometheus`（与业务端口同端口） |
| 服务监听地址 | 全部 `0.0.0.0`，Prometheus 容器可通过 `host.docker.internal` 访问 |
| 服务日志实际位置 | 当前是 `ticket_cloud/logs/*.json`（根目录启动）；历史上 `ticket-*/logs/*.json`（模块目录启动）。**Filebeat 必须同时覆盖两种** |
| 日志格式 | LogstashEncoder 输出，含 `@timestamp` / `message` / `logger_name` / `level` / `service` / `traceId`（MDC 有值时） |
| compose 可观测组件 | 已定义但**全部未启动**（profile `observability`），配置文件是空壳 |
| AlertManager 回调路径 | `/api/alert/webhook` 已存在于 notification-service，但**网关会 401**（不在公开路径白名单里） |

### 尚未核实的假设（执行时必须先验证）

| 项 | 验证方式 | 失败时的处置 |
|---|---|---|
| `.env` 里的镜像 tag 是否都存在于仓库 | 任务 2 步骤 1 逐个 `docker pull` | 换成仓库里实际存在的最近版本，`.env` 和 `.env.example` 同步改 |
| `host.docker.internal` 在容器内可解析 | 任务 2 步骤 8 | 改用宿主机局域网 IP |
| Kibana 8.19 的 data view API 路径 | 任务 3 步骤 5 | 路径不对就在 UI 里手动建，把结果记进实施记录 |
| AlertManager 是否接受 `webhook_configs[].url` | 任务 2 步骤 9 看日志 | 被拒就改用 `url_file` |

**不要凭记忆写坐标/参数。** 上面标记「已核实」的可以直接用，其余一律先验证。

---

## 任务 1：暴露应用指标

**文件：**
- 修改：7 个服务的 `pom.xml`（加 `micrometer-registry-prometheus`）
- 修改：7 个服务的 `application.yml`（actuator 暴露配置）
- 修改：`ticket-order-service/.../service/OrderService.java`（业务指标）
- 修改：`ticket-payment-service/.../service/PaymentService.java`（业务指标）
- 修改：`OrderServiceTest`、`PaymentServiceTest`（构造器多一个参数）

### 为什么需要业务指标

JVM/HTTP 指标是框架白送的，只能回答「服务活着吗、慢不慢」。
业务指标回答的是「有没有人下单、支付成功率多少」——这才是值班时最先看的东西。
Micrometer 的约定：点号转下划线，计数器补 `_total`，即 `ticket.orders.placed` → `ticket_orders_placed_total`。

> ⚠ **不要用 `created` 作为指标名的结尾**。实测把计数器命名为 `ticket.orders.created` 后，
> Prometheus 端点里出现的是 `ticket_orders_total` —— `_created` 是 OpenMetrics 的保留后缀
> （用于表示计数器创建时间），`PrometheusNaming.sanitizeMetricName` 会把它剥掉。
> 同样会被剥掉的还有 `_total` / `_bucket` / `_sum` / `_count` 等。

- [x] **步骤 1：7 个服务加 Prometheus 注册表**

在每个服务的 `<dependencies>` 里加（版本由 BOM 管理）：

```xml
    <!-- Prometheus 注册表。没有它 /actuator/prometheus 端点根本不存在。
         micrometer-core 由 actuator 传递进来，这里只缺「导出成 Prometheus 文本格式」这一层。 -->
    <dependency>
      <groupId>io.micrometer</groupId>
      <artifactId>micrometer-registry-prometheus</artifactId>
    </dependency>
```

- [x] **步骤 2：7 个服务暴露端点**

在每个服务的 `application.yml` 里，`management` 块（计划 5 已加 tracing）补上：

```yaml
management:
  endpoints:
    web:
      exposure:
        # 默认只暴露 health。不写 prometheus 的话，/actuator/prometheus 返回 404 ——
        # Prometheus 抓到的就是 404，targets 显示 DOWN。
        include: health,info,prometheus
  endpoint:
    health:
      show-details: always
  metrics:
    tags:
      # 统一加 application 标签，Grafana 里才能按服务拆分。
      # 不加的话只能靠 instance 标签（host:port）区分，可读性差。
      application: ${spring.application.name}
```

- [x] **步骤 3：order-service 加业务指标**

`OrderService` 构造器多一个 `MeterRegistry` 参数，字段：

```java
    private final MeterRegistry meterRegistry;
```

下单成功后（`return toResponse(...)` 之前）：

```java
        // 业务指标。名字用点分，Micrometer 会转成 ticket_orders_placed_total
        meterRegistry.counter("ticket.orders.placed").increment();
```

取消成功时（`return true` 之前）：

```java
        // 带标签的计数器：按原因拆分（TIMEOUT / USER / ...）
        meterRegistry.counter("ticket.orders.cancelled", "reason", reason).increment();
```

`OrderServiceTest` 里**两处**构造 `OrderService`（`setUp()` 和 `chaos_switch_throws_after_seat_lock`），
各加一个 `new SimpleMeterRegistry()` 参数（最后一个位置）。

- [x] **步骤 4：payment-service 加业务指标**

`PaymentService` 构造器多一个 `MeterRegistry`，在两个分支各记一次：

```java
        if (!success) {
            payment.setStatus("FAILED");
            paymentMapper.insert(payment);
            meterRegistry.counter("ticket.payment", "result", "failed").increment();
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付失败，请重试");
        }
```

成功分支（发完 Kafka 之后）：

```java
        meterRegistry.counter("ticket.payment", "result", "success").increment();
```

`PaymentServiceTest` 里**两处**构造点（第 35、93 行附近）各加 `new SimpleMeterRegistry()`。

- [x] **步骤 5：编译并跑测试**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -q clean install
```

预期：BUILD SUCCESS，全部测试通过。

> ⚠ `clean` 前必须先停掉 7 个 `java -jar` 进程，否则 Windows 会锁住 target 下的 jar，
> 报「另一个程序正在使用此文件」。

- [x] **步骤 6：重启服务并验证端点**

重启 7 个服务后：

```bash
curl -s http://127.0.0.1:8085/actuator/prometheus | head -20
curl -s http://127.0.0.1:8085/actuator/prometheus | grep -c "^http_server_requests_seconds"
curl -s http://127.0.0.1:8085/actuator/prometheus | grep "^ticket_orders"
```

预期：
- 返回 Prometheus 文本格式（`# HELP` / `# TYPE`）
- `http_server_requests_seconds` 计数 > 0
- 还没下过单时 `ticket_orders_placed_total` 可能不存在（计数器首次 `increment` 才出现），
  先下一单再看

7 个端口都要能取到：8080–8083、8085–8087。

如果各个微服务没有开放端口访问,那么就要去Prometheus的UI控制台，检查targets页面，确保7个服务都显示UP。
访问地址: http://127.0.0.1:9090/targets
访问 http://127.0.0.1:9090/query 可以输入 PromQL 查询语句，比如
```bash
# 用来看这一小时里，堆最高冲到多少，用来判断峰值，而不是看此刻瞬时值
max_over_time(jvm_memory_used_bytes{area="heap", instance="ticket-payment-service:8086"}[1h]) / 1024 / 1024 / 1024
# 1. 堆已使用（GB）
sum by (instance,app) (jvm_memory_used_bytes{area="heap"}) / 1024 / 1024 / 1024

# 2. 堆上限 Xmx（GB）
sum by (instance,app) (jvm_memory_max_bytes{area="heap"}) / 1024 / 1024 / 1024

# 3. 堆使用率 %（最常用！判断2G堆够不够）
sum by (instance,app) (jvm_memory_used_bytes{area="heap"}) 
/ sum by (instance,app) (jvm_memory_max_bytes{area="heap"}) * 100
```
- [x] **步骤 7：记录实际指标名**

把 8085 上出现的 HTTP/JVM 指标名记进实施记录，**Grafana 面板和告警规则要用真实的指标名**，
不能照抄教程（不同 Boot 版本命名会变）。

---

## 任务 2：Prometheus + Grafana + AlertManager

**文件：**
- 修改：`docker/prometheus/prometheus.yml`
- 修改：`docker/prometheus/alert-rules.yml`
- 修改：`docker/alertmanager/alertmanager.yml`
- 创建：`docker/grafana/provisioning/datasources/prometheus.yml`
- 创建：`docker/grafana/provisioning/dashboards/dashboards.yml`
- 创建：`docker/grafana/dashboards/ticket-overview.json`
- 修改：`docker/docker-compose.yml`（Grafana 挂载）
- 修改：`ticket-gateway/.../filter/JwtAuthFilter.java`（放行 webhook）

- [x] **步骤 1：拉取镜像（先验证 tag）**

```bash
cd /c/java/workspace/AICoding/ticket_cloud/docker
docker compose --profile observability pull
```

哪个镜像失败，就去仓库页找同大版本里存在的 tag，**同时改 `.env` 和 `.env.example`**。
不要把「拉不下来」当成网络问题直接跳过——先看报错是 `manifest unknown`（tag 不存在）
还是 `connection reset`（网络问题）。

- [x] **步骤 2：Prometheus 抓取配置**

`docker/prometheus/prometheus.yml` 整个替换为：

```yaml
global:
  scrape_interval: 15s
  evaluation_interval: 15s

rule_files:
  - /etc/prometheus/alert-rules.yml

alerting:
  alertmanagers:
    - static_configs:
        - targets: ["alertmanager:9093"]

scrape_configs:
  - job_name: prometheus
    static_configs:
      - targets: ["127.0.0.1:9090"]

  # 7 个微服务跑在宿主机上（不在 compose 网络里），用 host.docker.internal 访问。
  # 每个 target 单独打 application 标签 —— 面板和告警都按它分组。
  - job_name: ticket-services
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["host.docker.internal:8080"]
        labels: { application: ticket-gateway }
      - targets: ["host.docker.internal:8081"]
        labels: { application: ticket-user-service }
      - targets: ["host.docker.internal:8082"]
        labels: { application: ticket-movie-service }
      - targets: ["host.docker.internal:8083"]
        labels: { application: ticket-seat-service }
      - targets: ["host.docker.internal:8085"]
        labels: { application: ticket-order-service }
      - targets: ["host.docker.internal:8086"]
        labels: { application: ticket-payment-service }
      - targets: ["host.docker.internal:8087"]
        labels: { application: ticket-notification-service }

  - job_name: kafka-exporter
    static_configs:
      - targets: ["kafka-exporter:9308"]

  - job_name: mysqld-exporter
    static_configs:
      - targets: ["mysqld-exporter:9104"]

  - job_name: redis-exporter
    static_configs:
      - targets: ["redis-exporter:9121"]
```

- [x] **步骤 3：告警规则**

`docker/prometheus/alert-rules.yml`：

```yaml
groups:
  - name: ticket-cloud
    rules:
      - alert: ServiceDown
        # up == 0 表示 Prometheus 抓不到这个 target。
        # for: 1m 避免重启时的抖动直接触发告警。
        expr: up{job="ticket-services"} == 0
        for: 1m
        labels:
          severity: critical
        annotations:
          summary: "服务不可用：{{ $labels.application }}"
          description: "{{ $labels.instance }} 已连续 1 分钟抓取失败"

      - alert: HighHttp5xxRate
        expr: |
          sum by (application) (rate(http_server_requests_seconds_count{status=~"5.."}[1m]))
          /
          sum by (application) (rate(http_server_requests_seconds_count[1m]))
          > 0.05
        for: 2m
        labels:
          severity: warning
        annotations:
          summary: "5xx 比例过高：{{ $labels.application }}"
          description: "当前 5xx 占比 {{ $value | humanizePercentage }}"

      - alert: HighP99Latency
        expr: |
          histogram_quantile(0.99,
            sum by (le, application) (rate(http_server_requests_seconds_bucket[1m]))
          ) > 1
        for: 2m
        labels:
          severity: warning
        annotations:
          summary: "P99 延迟超过 1s：{{ $labels.application }}"
          description: "当前 P99 = {{ $value }}s"

      - alert: JvmHeapHigh
        expr: |
          sum by (application) (jvm_memory_used_bytes{area="heap"})
          /
          sum by (application) (jvm_memory_max_bytes{area="heap"})
          > 0.9
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "堆内存使用率超过 90%：{{ $labels.application }}"
          description: "当前 {{ $value | humanizePercentage }}"
```

**指标名以任务 1 步骤 7 记录的实际值为准。** 如果 `http_server_requests_seconds` 在这个版本里叫别的，
这里和面板都要同步改。

**关于 `application` 标签重复**：Micrometer 给每条指标打了一次 `application`，
Prometheus 的 `static_configs.labels` 又给整个 target 打了一次。
`honor_labels` 默认是 false → target 标签优先，指标自带的那个会被重命名成 `exported_application`。
两者值相同，按 `application` 分组的结果不受影响；但如果你在 `/graph` 里看到
`exported_application`，不要以为是配错了。
***
 **注意:样本量很小的时候，P99 波动巨大、没有参考意义**
   比如 5 分钟只有 10 条请求（样本量 = 10）：
   第 99% 位置≈第 10 条，也就是**最慢那一条**。
   此时 P99 = 最慢请求耗时，稍微来一个慢请求，P99 直接炸高，属于**统计噪音，不是真的服务恶化**。

行业常用经验阈值：

- 单窗口样本量 ≥1000：P99 比较可信
- 单窗口样本量 <100：P99 基本不能用来告警，很容易误报
- 单窗口 <20：基本失去分位数意义

👉 所以告警最好**加样本量过滤**：样本不够的时候不触发告警

```
# 同时满足：P99>0.5s 并且5分钟样本量>100
histogram_quantile(0.99, sum by (le, uri, application)(rate(http_server_requests_seconds_bucket{application="ticket-payment-service"}[5m]))) >0.5
AND
sum by(uri, application)(increase(http_server_requests_seconds_bucket{le="+Inf",application="ticket-payment-service"}[5m])) > 100
```
- [x] **步骤 4：AlertManager 指向 notification-service**

`docker/alertmanager/alertmanager.yml`：

```yaml
route:
  # group_by 决定哪些告警合并成一条通知。
  # alertname + application：同一个服务的同一类告警合并，不同服务分开。
  group_by: [alertname, application]
  group_wait: 10s
  group_interval: 30s
  repeat_interval: 5m
  receiver: ticket-webhook

receivers:
  - name: ticket-webhook
    webhook_configs:
      # 走网关，顺便验证「网关 → notification」这条路由。
      # host.docker.internal = 容器访问宿主机。
      - url: http://host.docker.internal:8080/api/alert/webhook
        # 恢复时也发一次，演练时能同时看到 firing 和 resolved 两条日志
        send_resolved: true
```

> 如果 AlertManager v0.34 因为 `url` 字段报错/警告，改成 `url_file: /etc/alertmanager/webhook-url`
> 并在同目录放一个只含 URL 的文本文件（记得在 compose 里也挂载）。

- [x] **步骤 5：网关放行 webhook**

`JwtAuthFilter.PUBLIC_PREFIXES` 加一项：

```java
            "/api/alert/webhook",
```

**为什么不直接指向 8087 绕开网关**：走网关才能验证 AlertManager → 网关 → 服务这条完整链路，
而且和真实项目里 webhook 统一从入口进来的做法一致。

**生产环境注意**：这个端点现在任何人可访问，必须加共享 token（Header 校验）或来源 IP 白名单。
本地学习环境先不引入，但要在演练手册里明确写出来。

- [x] **步骤 6：Grafana 数据源**

`docker/grafana/provisioning/datasources/prometheus.yml`：

```yaml
apiVersion: 1

datasources:
  - name: Prometheus
    # uid 固定写死，面板 JSON 里引用它。不写的话 Grafana 会随机生成，
    # 面板导入后会显示 "Datasource not found"。
    uid: prometheus
    type: prometheus
    access: proxy
    url: http://prometheus:9090
    isDefault: true
    editable: true
```

- [x] **步骤 7：Grafana 面板自动导入**

`docker/grafana/provisioning/dashboards/dashboards.yml`：

```yaml
apiVersion: 1

providers:
  - name: ticket
    orgId: 1
    folder: ""
    type: file
    disableDeletion: false
    updateIntervalSeconds: 10
    allowUiUpdates: true
    options:
      path: /var/lib/grafana/dashboards
```

`docker/grafana/dashboards/ticket-overview.json` 用下面的最小面板（4 个）：

```json
{
  "uid": "ticket-overview",
  "title": "Ticket Cloud Overview",
  "schemaVersion": 39,
  "refresh": "10s",
  "time": { "from": "now-1h", "to": "now" },
  "panels": [
    {
      "id": 1,
      "type": "timeseries",
      "title": "HTTP QPS by service",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 0 },
      "datasource": { "type": "prometheus", "uid": "prometheus" },
      "fieldConfig": { "defaults": { "unit": "reqps" }, "overrides": [] },
      "targets": [
        {
          "refId": "A",
          "expr": "sum by (application) (rate(http_server_requests_seconds_count[1m]))",
          "legendFormat": "{{application}}"
        }
      ]
    },
    {
      "id": 2,
      "type": "timeseries",
      "title": "HTTP P99 latency",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 0 },
      "datasource": { "type": "prometheus", "uid": "prometheus" },
      "fieldConfig": { "defaults": { "unit": "s" }, "overrides": [] },
      "targets": [
        {
          "refId": "A",
          "expr": "histogram_quantile(0.99, sum by (le, application) (rate(http_server_requests_seconds_bucket[1m])))",
          "legendFormat": "{{application}}"
        }
      ]
    },
    {
      "id": 3,
      "type": "timeseries",
      "title": "JVM heap usage",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 8 },
      "datasource": { "type": "prometheus", "uid": "prometheus" },
      "fieldConfig": { "defaults": { "unit": "percentunit", "max": 1, "min": 0 }, "overrides": [] },
      "targets": [
        {
          "refId": "A",
          "expr": "sum by (application) (jvm_memory_used_bytes{area=\"heap\"}) / sum by (application) (jvm_memory_max_bytes{area=\"heap\"})",
          "legendFormat": "{{application}}"
        }
      ]
    },
    {
      "id": 4,
      "type": "timeseries",
      "title": "Business: orders & payments",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 8 },
      "datasource": { "type": "prometheus", "uid": "prometheus" },
      "fieldConfig": { "defaults": { "unit": "short" }, "overrides": [] },
      "targets": [
        { "refId": "A", "expr": "sum by (application) (ticket_orders_placed_total)", "legendFormat": "created" },
        { "refId": "B", "expr": "sum by (reason) (ticket_orders_cancelled_total)", "legendFormat": "cancelled {{reason}}" },
        { "refId": "C", "expr": "sum by (result) (ticket_payment_total)", "legendFormat": "payment {{result}}" }
      ]
    }
  ],
  "templating": { "list": [] }
}
```

- [x] **步骤 8：compose 挂载 Grafana 配置**

`docker/docker-compose.yml` 的 `grafana` 服务 `volumes` 加两行：

```yaml
    volumes:
      - grafana-data:/var/lib/grafana
      # 数据源和面板都靠 provisioning 自动加载 —— 不用手点 UI，
      # 删了 grafana-data 卷重来也能恢复成一模一样的状态
      - ./grafana/provisioning:/etc/grafana/provisioning:ro
      - ./grafana/dashboards:/var/lib/grafana/dashboards:ro
```

- [x] **步骤 9：启动可观测栈**

```bash
cd /c/java/workspace/AICoding/ticket_cloud/docker
docker compose --profile observability up -d
docker compose --profile observability ps
```

先确认容器内能访问宿主机：

```bash
docker exec tc-elasticsearch curl -s -o /dev/null -w "%{http_code}\n" \
  http://host.docker.internal:8085/actuator/health
```

预期 `200`。如果不是：`host.docker.internal` 在你的 Docker 版本上不可用，
把 prometheus.yml 里的地址换成宿主机局域网 IP，并在实施记录里写明。

- [x] **步骤 10：验证 targets**

```bash
curl -s http://127.0.0.1:9090/api/v1/targets | python -c "
import json,sys
d=json.load(sys.stdin)['data']['activeTargets']
for t in d:
    print(t['labels'].get('job'), t['labels'].get('application',''), t['health'])
"
```

预期：7 个 `ticket-services` 全部 `up`，三个 exporter 全 `up`。

**如果某个 target 是 down**，先看 `lastError` 字段（在同一个 API 响应里），
常见原因：① 服务没启动；② 端口写错；③ actuator 没暴露（404）；④ host.docker.internal 不通。

- [x] **步骤 11：验证 Grafana**

浏览器打开 `http://127.0.0.1:3000`（admin / admin），
Dashboards → Ticket Cloud Overview。

预期：四个面板都有数据。没有数据的话先看 `Connections → Data sources → Prometheus → Test`。

- [x] **步骤 12：验证告警闭环**

停掉 seat-service（找一个可恢复的服务）：

```bash
PID=$(netstat -ano | grep LISTENING | grep ":8083\b" | awk '{print $5}' | head -1)
echo "killing seat-service pid=$PID"
taskkill //F //PID $PID
```

等 **约 2 分钟**（scrape 15s + `for: 1m` + 评估周期），然后：

```bash
# Prometheus 里告警是否变为 firing
curl -s http://127.0.0.1:9090/api/v1/alerts | head -c 600
# AlertManager 是否收到
curl -s http://127.0.0.1:9093/api/v2/alerts | head -c 600
# notification-service 是否收到 webhook
grep -a "webhook" /tmp/tc/ticket-notification-service.log | tail -3
```

预期：三处都能看到 `ServiceDown`。

然后重启 seat-service，再等 2 分钟，确认收到 `resolved`（`send_resolved: true`）。

---

## 任务 3：ELK 日志链路

**文件：**
- 修改：`docker/filebeat/filebeat.yml`
- 修改：`docker/logstash/pipeline/logstash.conf`
- 修改：`docker/docker-compose.yml`（如需调整挂载）

- [x] **步骤 1：修正 Filebeat 采集路径**

当前配置只扫 `ticket-*/logs/*.json`，而现在的启动方式把日志写在**项目根目录的 `logs/`**。
两个路径都要覆盖，否则 Filebeat 找不到任何文件——症状是 Kibana 里一条日志都没有，
但 Filebeat 进程是 healthy 的。

`docker/filebeat/filebeat.yml`：

```yaml
filebeat.inputs:
  - type: filestream
    id: ticket-app-logs
    paths:
      # 两种启动方式产生的日志位置不同，都要覆盖：
      #   java -jar 从项目根启动   -> logs/*.json
      #   IDE / spring-boot:run    -> ticket-<service>/logs/*.json
      - /var/log/ticket/logs/*.json
      - /var/log/ticket/ticket-*/logs/*.json
    parsers:
      - ndjson:
          # 把 JSON 字段摊到事件顶层（而不是塞进 json.*），Kibana 里可以直接按 traceId 搜
          target: ""
          add_error_key: true

processors:
  # 补一个环境标签，将来多环境共用 ES 时用来过滤
  - add_fields:
      target: ""
      fields:
        env: local

output.kafka:
  hosts: ["kafka:9092"]
  topic: "ticket.logs"
  # 用 service 字段做分区键，保证同一服务的日志有序
  partition.hash:
    hash: ["service"]
    reachable_only: true

logging.level: info
```

- [x] **步骤 2：Logstash 管道**

`docker/logstash/pipeline/logstash.conf`：

```ruby
input {
  kafka {
    bootstrap_servers => "kafka:9092"
    topics => ["ticket.logs"]
    group_id => "logstash-group"
    # Filebeat 发到 Kafka 的消息体就是整个事件的 JSON，所以用 json codec 解码
    codec => json
    # 从最早开始读，方便反复演练；生产要改成 latest 或按需保留
    auto_offset_reset => "earliest"
  }
}

filter {
  # Filebeat 的时间戳是「采集时间」。应用自己写的 @timestamp 如果被保留下来，
  # 这里会用它覆盖；没有则保持采集时间。
  date {
    match => ["[@timestamp]", "ISO8601"]
    target => "@timestamp"
    tag_on_failure => ["_dateparsefailure"]
  }

  # 把 level 统一成大写，Kibana 里过滤方便
  mutate {
    uppercase => ["level"]
    remove_field => ["event.original", "agent", "host", "log", "input", "ecs"]
  }
}

output {
  elasticsearch {
    hosts => ["http://elasticsearch:9200"]
    index => "ticket-logs-%{+YYYY.MM.dd}"
    # 让 Logstash 自己管理索引模板；关掉的话字段类型要靠 ES 动态映射猜
    manage_template => true
  }

  # 调试期把处理结果打到容器日志，确认链路通了就可以注释掉
  stdout { codec => rubydebug }
}
```

- [x] **步骤 3：重启采集组件**

```bash
cd /c/java/workspace/AICoding/ticket_cloud/docker
docker compose --profile observability up -d --force-recreate filebeat logstash
docker logs --tail 30 tc-filebeat
docker logs --tail 30 tc-logstash
```

Filebeat 日志里应该有 `Harvester started`；Logstash 里应该没有 pipeline error。

- [x] **步骤 4：验证数据进了 ES**

```bash
sleep 20
curl -s "http://127.0.0.1:9200/_cat/indices/ticket-logs-*?v"
curl -s "http://127.0.0.1:9200/ticket-logs-*/_count"
```

预期：索引存在，`count > 0`。

**count 是 0** 时按顺序排查：
1. `docker logs tc-filebeat` —— 有没有读到文件
2. `docker exec tc-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server 127.0.0.1:9092 --describe --topic ticket.logs` —— 消息有没有进 Kafka
3. `docker logs tc-logstash` —— 有没有解析/写入错误

- [x] **步骤 5：建 Kibana data view**

```bash
curl -s -X POST http://127.0.0.1:5601/api/data_views/data_view \
  -H 'kbn-xsrf: true' -H 'Content-Type: application/json' \
  -d '{"data_view":{"title":"ticket-logs-*","timeFieldName":"@timestamp"}}'
```

预期返回 `{"data_view":{...}}`。如果 API 路径变了（返回 404），
就在 Kibana UI 里：Stack Management → Data Views → Create data view。

浏览器打开 `http://127.0.0.1:5601` → Discover → 选 `ticket-logs-*`。

- [x] **步骤 6：按 traceId 串日志和链路**

发一次下单请求：

```bash
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" -d '{"username":"carol","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
curl -s -X POST http://127.0.0.1:8080/api/order \
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"scheduleId":1,"seatIds":[44]}'
```

从日志里取一个 traceId（命令在项目根 `ticket_cloud` 下执行）：

```bash
TRACE=$(grep -a -o '"traceId":"[0-9a-f]*"' logs/ticket-order-service.json | tail -1 | cut -d'"' -f4)
echo "TRACE=$TRACE"
```

然后按它查 ES：

```bash
curl -s "http://127.0.0.1:9200/ticket-logs-*/_search" -H 'Content-Type: application/json' -d "
{\"query\":{\"term\":{\"traceId\":\"$TRACE\"}},\"size\":20}" | head -c 800
```

预期：返回多个服务的日志，**traceId 相同**。

再打开 `http://127.0.0.1:9411/trace/<traceId>`，对比时间线。

**这一步是整个可观测栈的收口**：同一笔业务，日志（ELK）、指标（Prometheus）、链路（Zipkin）
三个视角能对上同一个 traceId。

- [x] **步骤 7：验证告警日志也进了 ELK**

任务 2 步骤 12 产生的 webhook 日志，搜索 `收到告警` 或 `ticket-notification-service` + `WARN`：

```bash
curl -s "http://127.0.0.1:9200/ticket-logs-*/_search" -H 'Content-Type: application/json' \
  -d '{"query":{"bool":{"must":[{"term":{"service":"ticket-notification-service"}},{"term":{"level":"WARN"}}]}},"size":5}' | head -c 600
```

预期：能看到告警 webhook 的日志。这验证了「告警链路产生的日志也被日志链路采到了」。

---

## 实施记录（2026-10-17/18 执行）

### 镜像 tag 全部存在

```
prom/prometheus:v3.15.0                  381MB   ✅
prom/alertmanager:v0.34.1                124MB   ✅
grafana/grafana:13.2.4                   1.94GB  ✅
docker.elastic.co/elasticsearch:8.19.23  2.18GB  ✅
docker.elastic.co/kibana:8.19.23         2.22GB  ✅
docker.elastic.co/logstash:8.19.23       1.52GB  ✅（拉了约 40 分钟，见下）
docker.elastic.co/beats/filebeat:8.19.23 619MB   ✅
danielqsj/kafka-exporter:v1.10.0          46.6MB ✅
prom/mysqld-exporter:v0.20.0              34.3MB ✅
oliver006/redis_exporter:v1.93.0          15.8MB ✅
```

Logstash 的大层在 docker.elastic.co 上下载极慢（>30 分钟无进度），但最终成功。
中途停掉 compose pull、单独 `docker pull` 后恢复正常（之前并发 pull 可能互相等了）。

### 五个新踩的坑

**1. `_created` 是 Prometheus 保留后缀，会被静默剥掉**

计数器命名为 `ticket.orders.created` 时，`/actuator/prometheus` 里出现的是
`ticket_orders_total` —— `PrometheusNaming.sanitizeMetricName` 会把保留后缀
（`_total` / `_created` / `_bucket` / `_sum` / `_count` / ...）去掉。
改名为 `ticket.orders.placed` → `ticket_orders_placed_total`，实测正确。

**2. Filebeat 在 Windows 上因配置文件权限拒绝启动**

```
Exiting: error loading config file: config file ("filebeat.yml") can only be
writable by the owner but the permissions are "-rwxrwxrwx"
```

挂载进容器的文件在 Windows 上显示为 777。修复：compose 里给 filebeat 加

```yaml
    command: ["-e", "--strict.perms=false"]
```

生产环境应该修文件权限，而不是关掉检查。

**3. Kafka 只广播 `127.0.0.1:9092`，compose 网络里的客户端连不上**

现象：Filebeat/Logstash bootstrap 到 `kafka:9092` 成功，随后报
`Node may not be available` / `dial tcp 172.18.0.4:9094: connect: connection refused`
—— 因为 Kafka 在元数据里返回的是 advertised listener，而客户端拿到的是
`127.0.0.1:9092`（在容器内指向它自己）。

修复：给 Kafka 增加一个 INTERNAL listener（**宿主机侧行为不变**）：

```yaml
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093,INTERNAL://:9094
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://127.0.0.1:9092,INTERNAL://kafka:9094
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT,INTERNAL:PLAINTEXT
```

然后把三个容器内的客户端改到 `kafka:9094`：Filebeat 的 `output.kafka.hosts`、
Logstash 的 `bootstrap_servers`、kafka-exporter 的 `--kafka.server`。
7 个微服务仍然用 `127.0.0.1:9092`，不受影响。

**4. `jvm_memory_max_bytes` 在 Eden/Survivor 上是 -1**

G1 只给 Old Gen 报真实上限，Eden/Survivor 报 `-1.0`（未定义）。
求和做分母时虽然只少了 2 个字节、结果近似正确，但换 ZGC（全 -1）会失真。
规则和面板统一改成 `jvm_memory_max_bytes{area="heap"} > 0`。

**5. ES 的 `service` / `level` 是 `text` 类型，term 查询查不到**

Logstash 动态映射把字符串映射成 `text` + `.keyword` 子字段。
`{"term":{"service":"ticket-notification-service"}}` 返回 0 条 ——
因为 text 字段被分词成 `ticket` / `notification` / `service`。
查询要么用 `match_phrase`，要么用 `service.keyword`。
（`traceId` 是 32 位十六进制，分词后仍是单个 token，所以 term 查询能用。）

### 实测结果

| 验证项 | 结果 |
|---|---|
| 7 个服务的 `/actuator/prometheus` | 全部 200 |
| Prometheus targets | 11 个全部 up（7 服务 + 4 exporter） |
| Grafana 自动供数 | 数据源 `prometheus` + 面板 `ticket-overview` 均已加载，无需手动操作 |
| 面板查询 | QPS / P99 / 堆使用率 / 业务指标 4 类查询都返回数据 |
| 业务指标 | `ticket_orders_placed_total=1`、`ticket_payment_total{result="success"}=1` |
| `host.docker.internal` | 容器内 curl 宿主 8085 返回 200 |
| 告警闭环 | `up==0` → 1 分钟后 firing → AlertManager active → notification 日志出现 `status=firing`；服务恢复后收到 `status=resolved` |
| ES 索引 | `ticket-logs-2026.10.17`，14522 条（Filebeat 首次扫到 21 个日志文件） |
| Kibana data view | `POST /api/data_views/data_view` 成功（8.19 路径未变） |
| AlertManager `url` 字段 | v0.34.1 接受，无弃用报错 |
| 三支柱关联 | 同一个 traceId：ES 里 11 条日志（3 个服务），Zipkin 里 11 个 span（6 个服务） |

**关于日志量的说明**：首次启动 Filebeat 会把历史日志全量采集（14522 条），
之后是增量。`ticket.logs` 主题会自动创建。

### 未执行 / 需要用户决定的部分

- **计划里的 `git commit` 步骤全部跳过**（按用户要求不自动提交）。
- **`.env` 未改动**：所有镜像 tag 都直接可用，不需要改。

### 生产环境必须改的清单（给演练手册用）

1. `.env` 里的弱口令与本机固定值（MySQL root、Nacos token、Grafana admin）
2. `/api/alert/webhook` 目前完全公开 → 加共享 token 或 IP 白名单
3. ES 的 `xpack.security.enabled=false` → 开启 TLS + 认证
4. Filebeat 的 `--strict.perms=false` → 改为修正文件权限
5. 所有端口目前只绑 `127.0.0.1`（本地安全，生产要按需开放）
6. ES/Logstash 的堆大小（1g / 512m）按数据量调整
7. `/actuator/prometheus` 与业务同端口暴露 → 生产建议拆到独立的 management 端口并加访问控制

---

## 本计划的完成标志

- [x] 7 个服务的 `/actuator/prometheus` 都返回指标
- [x] Prometheus 里 7 个服务 target 全部 `up`
- [x] Grafana 四个面板有数据
- [x] 停掉一个服务 → `ServiceDown` 在 Prometheus、AlertManager、notification 日志三处都出现
- [x] 服务恢复后收到 `resolved`
- [x] ES 里有 `ticket-logs-*` 索引且文档数持续增长
- [x] Kibana 里能按 `traceId` 搜到跨多个服务的日志
- [x] 同一个 traceId 在 Kibana / Zipkin / Grafana（按服务过滤）里指向同一笔业务

## 给计划 7 的输入

本计划结束后，剩下的工作是把前面所有计划串成**可复现的演练手册**：

1. 14 章：环境准备 → 启动 → 各组件验证 → 故障演练 → 观测 → 收尾
2. `scripts/` 目录：一键启动、一键停止、各项验证脚本
3. 每个演练给出「预期看到的输出」，让读者能自己判断成功与否
4. 把本计划记录的所有「生产环境必须改」项汇总成一章（弱口令、公开端点、内存配置等）
