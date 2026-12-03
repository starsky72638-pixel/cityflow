# CityFlow 可观测性配置规划

> 文档编号：02
> 启用阶段：**阶段 1 埋点**（只做 Actuator + 日志），**阶段 6 完整**（Prometheus + Grafana + SkyWalking）
> 前置文档：00-infra-setup-plan.md
> 核心原则：**埋点是写代码时顺手做的，不是上线前补的。** 阶段 1 不做，阶段 6 要回头改 11 个服务。

---

## 0. 三条柱子，各管什么

| 柱子 | 回答什么问题 | 工具 |
|---|---|---|
| Metrics（指标） | 系统现在健康吗？QPS、延迟、错误率多少？ | Actuator + Micrometer + Prometheus + Grafana |
| Tracing（链路） | 这一次请求慢在哪一跳？ | SkyWalking |
| Logging（日志） | 这次请求到底发生了什么？ | Logback + traceId |

三者靠 **traceId** 串起来：从 Grafana 看到延迟飙高 → 去 SkyWalking 找到慢的那一跳 → 拿 traceId 去日志里看具体报错。

**没有 traceId 的日志，在前面的链路和指标面前等于废纸。**

---

## 1. Actuator（阶段 1 必配）

### 1.1 端点暴露

| 端点 | 是否暴露 | 用途 |
|---|---|---|
| `health` | 是 | K8s 探针、人工检查 |
| `info` | 是 | 版本号、构建时间（便于确认部署的是哪个镜像） |
| `metrics` | 是 | Micrometer 原始指标 |
| `prometheus` | 是 | Prometheus 抓取格式 |
| `circuitbreakers` | 是 | 熔断器状态（01 文档要求） |
| `env` / `configprops` | **仅 local** | 排查配置不生效 |
| `shutdown` | **禁止** | 暴露出去等于给了别人一个关机按钮 |
| `heapdump` / `threaddump` | 仅 local | 排查 OOM、线程死锁 |

配置要点：`management.endpoints.web.exposure.include` 采用**白名单**，不用 `*`。生产环境默认只暴露健康检查。

### 1.2 健康检查分组（K8s 探针要用）

必须开启探针分组：

- `management.endpoint.health.probes.enabled=true`
- 存活探针：`/actuator/health/liveness` —— 只判断进程是否活着，**不能包含数据库检查**
- 就绪探针：`/actuator/health/readiness` —— 包含数据库、Redis、Kafka 连通性

**这两者混用是 K8s 上最危险的低级错误**：如果把数据库检查放进 liveness，数据库抖一下，K8s 会认为进程死了，把**所有副本同时重启**，故障从「数据库慢」升级成「全站不可用」。

### 1.3 自定义健康指示器

需要自己写的两个：

| 指示器 | 判断逻辑 |
|---|---|
| `redisGeoHealth` | `GEOADD` 一个探针点再删掉，确认 GEO 命令可用 |
| `kafkaLagHealth` | 消费组 lag 超过阈值则 DOWN（阈值见 §5） |

只做 `ping` 是不够的——`ping` 通但 GEO 命令不可用（比如 Redis 版本不对）的情况真实存在。

---

## 2. 指标（阶段 1 定义，阶段 6 接大盘）

### 2.1 依赖与路径

- 依赖：`micrometer-registry-prometheus`（Boot 3 已内含 Micrometer，只需加这个 registry）
- 抓取路径：`/actuator/prometheus`
- 默认自带：JVM 内存/GC/线程、HTTP 请求数/耗时分布、连接池（Hikari）、Kafka 客户端指标

### 2.2 必须自埋的业务指标

框架自带的指标只能告诉你「慢」，不能告诉你「哪个业务在慢」。下面这些要在写业务代码时一起埋：

| 指标名 | 类型 | 标签 | 为什么必须有 |
|---|---|---|---|
| `cf_trip_created_total` | Counter | `city`, `status` | 叫车量，业务大盘第一行 |
| `cf_dispatch_duration_seconds` | Timer | `city`, `result` | 派单耗时，核心 SLA |
| `cf_dispatch_no_driver_total` | Counter | `city` | 无运力次数，直接对应业务问题 |
| `cf_driver_location_write_total` | Counter | `city` | 位置流写入量，验证 1 万 TPS 设计 |
| `cf_cache_hit_ratio` | Gauge | `cache` | 缓存命中率，低于阈值说明缓存设计有问题 |
| `cf_kafka_consumer_lag` | Gauge | `topic`, `group` | 消费积压，削峰能不能兜住 |
| `cf_idempotent_reject_total` | Counter | `biz` | 幂等拦截次数，验证防重是否生效 |
| `cf_circuit_state` | Gauge | `name` | 熔断器状态（0 关闭 / 1 半开 / 2 打开） |

命名规范：**统一 `cf_` 前缀**（Prometheus 里下划线），语义用 `_total`（计数）、`_seconds`（耗时）、`_ratio`（比例）后缀。

标签基数警告：**不要用 `userId`、`tripId` 这种高基数值做标签**，会撑爆 Prometheus。标签只能是 `city`、`status` 这类有限枚举。

---

## 3. 链路追踪：用 SkyWalking，不用 Micrometer Tracing

### 3.1 二选一，不能都上

| 方案 | 侵入性 | 跨服务 | 建议 |
|---|---|---|---|
| Micrometer Tracing + Brave | 要在代码里传 context，日志要手动塞 MDC | 需要每个服务都配 | 放弃 |
| **SkyWalking Agent** | **零代码改动**，启动加 `-javaagent` | 自动串联 | **采用** |

理由：SkyWalking agent 通过字节码增强自动埋点，不用改一行业务代码；同时它自带服务拓扑图和 JVM 指标，一套解决链路的全部问题。两套一起上会出现两套 traceId，日志里到底打哪一个会变成长期混乱。

### 3.2 启动参数

每个服务统一加：

```
-javaagent:D:/tools/skywalking-agent/skywalking-agent.jar
-Dskywalking.agent.service_name=cityflow-trip
-Dskywalking.collector.backend_service=127.0.0.1:11800
```

| 项 | 说明 |
|---|---|
| `service_name` | 必须等于 `spring.application.name`，否则拓扑图里对不上 |
| `backend_service` | OAP 接收端口 `11800`（不是 UI 的 18080） |
| UI 端口 | 默认 8080，**必须改 18080**，否则和网关冲突（见 00 文档端口规划） |

### 3.3 阶段拆分

- **阶段 1–5**：不用 SkyWalking，只在日志里打自生成的 traceId（UUID 放 MDC），保证日志能串起来
- **阶段 6**：上 agent，traceId 自动注入 MDC，日志格式不用改

这个顺序的好处：日志规范从第一天就正确，后面换实现不用返工。

---

## 4. 日志规范（阶段 1 必须定）

### 4.1 格式（固定，不许各服务自定义）

```
时间 | 级别 | 服务名 | traceId | 线程 | 类名 | 消息
2026-11-24 11:55:12.345 INFO  cityflow-trip a1b2c3d4 http-nio-8085-exec-1 TripService : 订单创建成功 tripId=1001
```

关键点：

- **traceId 必须在固定位置**，便于 `grep` 和日志平台按列解析
- 消息里带业务主键（`tripId=1001`），这是日后查问题的唯一线索
- 不用彩色输出、不用多行格式（容器日志按行采集，多行会被拆散）

### 4.2 异步与落盘

| 项 | 取值 | 原因 |
|---|---|---|
| Appender | 统一 **stdout** | 容器化后由 Docker/K8s 采集，服务自己写文件会在容器里堆积、丢失 |
| AsyncAppender | `queueSize=2048`、`neverBlock=true`、`discardingThreshold=0` | 日志不能拖慢业务；队列满时丢日志而不是阻塞线程 |
| 本地文件（仅 local） | 单文件 100MB 滚动、保留 7 天、总量上限 1GB | 本机调试方便 |
| 编码 | UTF-8 | Windows 默认 GBK，必配，否则中文乱码 |

### 4.3 级别规范

| 环境 | 根级别 | 业务包 |
|---|---|---|
| local | `INFO` | `com.cityflow` = `DEBUG` |
| 其他 | `INFO` | `com.cityflow` = `INFO` |

### 4.4 六条禁止（都是线上事故的常见来源）

1. 禁止 `System.out.println`（绕过日志框架，没有级别、没有 traceId、不进采集）
2. 禁止在循环体内打日志（1 万条位置上报 = 1 万行日志，磁盘和 IO 直接爆）
3. 禁止打印完整大对象（用关键字段拼串，`toString` 里嵌套三层对象会打几十 KB）
4. 禁止明文打印手机号、身份证、token（脱敏成 `138****1234`）
5. 禁止 `catch` 后只打 `e.getMessage()`（丢堆栈，等于没打）
6. 禁止用日志代替异常处理（打了 ERROR 又吞掉异常，比不处理更难查）

---

## 5. Prometheus + Grafana（阶段 6）

### 5.1 抓取配置要点

服务跑在宿主机、Prometheus 跑在容器里时，target 必须用 `host.docker.internal`，写 `localhost` 抓的是容器自己：

| target | 说明 |
|---|---|
| `host.docker.internal:8081` | user |
| `host.docker.internal:8084` | dispatch |
| `host.docker.internal:8085` | trip |

服务进 K8s 后改成 Pod 注解自动发现（`prometheus.io/scrape: "true"`），配置随之切换。

### 5.2 四张必须有的盘

| 大盘 | 核心面板 |
|---|---|
| **总览** | 总 QPS、P99 延迟、错误率、在线司机数、进行中订单数 |
| **派单** | 派单 QPS、派单耗时分布、无运力率、重复派单拦截次数 |
| **中间件** | Redis 命中率与内存、MySQL 连接池使用率与慢查询数、Kafka 各 topic lag |
| **JVM** | 堆使用、GC 次数与停顿、线程数、CPU |

### 5.3 告警阈值（写死，别凭感觉调）

| 指标 | 告警阈值 | 严重级别 | 说明 |
|---|---|---|---|
| P99 延迟 | > 500ms 持续 5min | P1 | 核心链路 SLA |
| 错误率（5xx） | > 1% 持续 3min | P1 | |
| Kafka 消费 lag | > 10000 持续 5min | P2 | 削峰能力到顶 |
| 缓存命中率 | < 90% 持续 10min | P2 | 缓存设计或 TTL 有问题 |
| 连接池使用率 | > 80% 持续 5min | P2 | 逼近打满 |
| 熔断器状态 | 任一 `OPEN` | P1 | 依赖已不可用 |
| 无运力率 | > 20% 持续 10min | P2 | 业务问题，不是技术问题 |

告警要能说明「哪个城市、哪个服务」，所以指标标签里必须带 `city`。

---

## 6. 排障标准流程（别乱猜，按顺序走）

```
1. 看大盘      → 哪个服务、哪个接口的指标异常？
2. 看链路      → 用 SkyWalking 找到慢的那一跳
3. 拿 traceId  → 去日志里看这一跳的具体报错
4. 看资源      → 该实例 CPU/GC/连接池是否到顶
5. 看慢 SQL    → 若是 DB 慢，用 slow_query_log 定位具体语句
```

每一步的判据要写清楚，否则「排障」就变成「重启试试」：

| 步骤 | 判据 | 结论 |
|---|---|---|
| 大盘 | 延迟高但错误率低 | 慢，不是挂 → 查下游耗时 |
| 大盘 | 错误率陡增 | 挂 → 查日志异常类型 |
| 链路 | 某一跳耗时占 90% | 瓶颈就是它，不用再看别的 |
| 资源 | GC 停顿 > 200ms | 内存问题 → 查堆、查大对象 |
| 资源 | 连接池 wait > 0 | 池太小或连接泄漏 |

---

## 7. 阶段验收

| 阶段 | 验收标准 |
|---|---|
| 1 | 访问 `/actuator/health` 返回 `UP`；日志里每行都有 traceId；日志文件/控制台中文不乱码 |
| 2 | `/actuator/prometheus` 能看到 `jvm_memory_used_bytes` 和自定义 `cf_trip_created_total` |
| 5 | `/actuator/circuitbreakers` 能看到熔断器状态；日志里出现 `CLOSED → OPEN` 的 WARN |
| 6 | Grafana 四张盘有数据；SkyWalking 拓扑图出现 6 个以上服务节点；一次叫车能查到跨 5 个服务的完整 trace |

---

## 8. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-11-24 | 初版：确立 Actuator 端点白名单、探针分组、业务指标清单、日志格式、告警阈值 |
