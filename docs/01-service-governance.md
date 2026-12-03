# CityFlow 服务治理配置规划

> 文档编号：01
> 启用阶段：**阶段 2**（服务拆分时）
> 前置文档：00-infra-setup-plan.md（中间件配置）
> 本文不含 Java 业务代码，只定配置规则与参数取值

---

## 0. 本文覆盖什么

服务拆开之后，第一批问题一定集中在这五处：注册发现找不到、网关路由 404、Feign 调用超时、一个服务慢了拖垮全部、重复请求写了两条数据。

本文按这个顺序定规则：

| 节 | 主题 | 解决什么 |
|---|---|---|
| 1 | Eureka 注册发现 | 服务明明起来了却调不到 |
| 2 | Gateway 路由 | 前端只认一个入口 |
| 3 | Gateway 限流 | 洪峰不进后端 |
| 4 | Feign 超时与重试 | 一个慢调用拖死整条链路 |
| 5 | Resilience4j 熔断降级 | 依赖挂了不要跟着挂 |
| 6 | 幂等与一致性 | 重复请求、跨服务数据不一致 |

---

## 1. Eureka 注册发现

### 1.1 服务端参数（`cityflow-registry`，端口 8761）

| 参数 | 本地取值 | 生产取值 | 原因 |
|---|---|---|---|
| `eureka.server.enable-self-preservation` | `false` | `true` | 本地关掉，否则心跳丢失不摘实例，改了代码重启后旧实例一直挂着 |
| `eureka.server.eviction-interval-timer-in-ms` | `5000` | `60000` | 本地 5 秒扫一次下线实例，不用等默认 60 秒 |
| `eureka.server.response-cache-update-interval-ms` | `3000` | `30000` | 注册表缓存刷新间隔 |

### 1.2 客户端参数（除 registry 外所有服务）

| 参数 | 本地取值 | 默认值 | 不调会怎样 |
|---|---|---|---|
| `eureka.client.registry-fetch-interval-seconds` | `5` | 30 | 新服务起来后，别的服务最多 30 秒才看得见 |
| `eureka.instance.lease-renewal-interval-in-seconds` | `5` | 30 | 心跳太慢，下线检测滞后 |
| `eureka.instance.lease-expiration-duration-in-seconds` | `15` | 90 | 必须 ≥ 续约间隔的 3 倍 |
| `eureka.instance.instance-id` | `${spring.application.name}:${server.port}:${random.value}` | 主机名 | 同一台机器跑两个实例会互相覆盖注册信息 |
| `eureka.instance.prefer-ip-address` | `true` | false | 容器/多网卡环境下主机名解析不到 |

### 1.3 命名铁律

`spring.application.name` 必须与模块名完全一致（`cityflow-trip`），因为：

- Eureka 里注册的是这个名字
- Gateway 路由写的是 `lb://cityflow-trip`
- Feign 的 `@FeignClient(name = "cityflow-trip")` 用的也是它

**三处任何一处不一致，就是 404 或 `No instances available`。** 这是拆分阶段最高频的故障。

---

## 2. Gateway 路由

### 2.1 一个必须先知道的约束

`cityflow-gateway` 用 **WebFlux 版** Gateway，**绝对不能引入 `spring-boot-starter-web`**。

引入就会报：

```
Spring MVC found on classpath, which is incompatible with Spring Cloud Gateway.
```

排查方向：检查是不是某个公共模块（如 `cityflow-common`）里带进了 `starter-web`，被传递依赖过来。公共模块只放 DTO 和工具类，不放 web 依赖。

### 2.2 路由规则

| 路由 | 断言 | 过滤器 | 转发目标 |
|---|---|---|---|
| `/api/passenger/**` | `Path=/api/passenger/**` | `StripPrefix=2` + JWT 校验 | `lb://cityflow-user` |
| `/api/driver/**` | `Path=/api/driver/**` | `StripPrefix=2` + JWT | `lb://cityflow-driver` |
| `/api/trip/**` | `Path=/api/trip/**` | `StripPrefix=2` + JWT | `lb://cityflow-trip` |
| `/api/location/**` | `Path=/api/location/**` | JWT | `lb://cityflow-location` |
| `/ws/**` | `Path=/ws/**` | 无鉴权（握手时校验 token） | `lb://cityflow-notify` |

约定：
- 对外路径统一 `/api/{域}/**`，内部服务路径不带前缀，靠 `StripPrefix` 剥掉
- 鉴权只在网关做一次，后端服务不再重复校验（但要校验内部调用签名，阶段 5 再补）
- 路由配置写在 `application.yml`，不写死在代码里

### 2.3 JWT 校验放在 GlobalFilter

用 `GlobalFilter` + `Ordered`，不用 `GatewayFilter`：

- GlobalFilter 对所有路由生效，新加服务不用改鉴权逻辑
- 白名单（登录、健康检查）在 filter 内部判断，配置化

校验通过后把 `userId`、`role` 写进请求头传给下游，下游直接读头，不再解析 token。

### 2.4 灰度分流（阶段 5）

按请求头 `X-Canary: true` 或用户 ID 尾号取模，把 10% 流量导到新版本实例。

实现方式：自定义 `ServiceInstanceListSupplier`，按实例 metadata 里的 `version` 字段过滤。不放 Gateway 层做，放负载均衡层做，这样其他服务间调用也能复用。

---

## 3. Gateway 限流

### 3.1 用内置的 RequestRateLimiter

底层是 **Redis + Lua 的令牌桶**，和 00 文档里 Redis 规划中的 `cf:rate:gw:*` key 对应。

| 参数 | 取值（叫车接口） | 含义 |
|---|---|---|
| `redis-rate-limiter.replenish-rate` | `1500` | 每秒补充令牌数 = 稳态 QPS |
| `redis-rate-limiter.burst-capacity` | `3000` | 桶容量 = 允许的瞬时突发 |
| `redis-rate-limiter.requested-tokens` | `1` | 每请求消耗令牌数（重接口可设 2–5） |

取值依据：00 文档假设峰值 2000 QPS，限流阈值设 1500，超出部分返回排队号而不是打到后端。

> 配置失效自查：Gateway 4.x 起参数改为 kebab-case（`replenish-rate`）。写成驼峰 `replenishRate` 时**不报错但不生效**。

### 3.2 KeyResolver 三级维度

| 维度 | key | 适用 |
|---|---|---|
| 按用户 | `userId` | 防单用户狂刷叫车 |
| 按 IP | `remoteAddr` | 未登录接口（登录、验证码） |
| 按城市 | 请求头 `X-City-Id` | 热门商圈单独限流 |

一个路由只能绑一个 KeyResolver，所以按「用户优先、无用户降级到 IP」写在一个 resolver 里。

### 3.3 被限流后的响应

不能直接抛 429 让前端白屏。约定：

- 返回 HTTP 429 + 业务码 `RATE_LIMITED`
- body 里带 `retryAfter`（秒）和 `queueToken`（排队号，写 Redis ZSet）
- 前端据此显示「前方排队 N 人」并轮询

这三层是配套的：**限流 → 排队 → 轮询**，只做限流不做排队，用户体验就是「点了没反应」。

---

## 4. Feign 超时与重试

### 4.1 默认值必须改

Spring Cloud OpenFeign 默认 `connectTimeout=10s`、`readTimeout=60s`。一个下游卡住，调用方线程池 60 秒就被抽干。

| 参数 | 取值 | 说明 |
|---|---|---|
| `connect-timeout` | `1000` | 连不上要快速失败 |
| `read-timeout` | `3000` | 普通查询 3 秒；派单类可放宽到 5 秒 |
| `logger-level` | `basic`（local `full`） | 只记方法、URL、耗时、状态码 |

### 4.2 重试规则（严格限制）

| 规则 | 说明 |
|---|---|
| 只对 **GET / 幂等接口** 重试 | POST 创建订单重试 = 重复下单 |
| 最多重试 1 次 | 重试是放大器，下游已经过载时重试会雪崩 |
| 重试间隔带退避 | 100ms 起，避免同时打过去 |
| 超时不重试 | 超时说明下游处理慢，重试只会更慢 |

Spring Cloud OpenFeign 默认 `Retryer.NEVER_RETRY`（不重试），**保持默认就是对的**，只在明确幂等的接口上开。

### 4.3 降级 fallback

| 调用 | 降级返回 |
|---|---|
| trip → pricing（估价） | 返回缓存里的上次规则计算值 |
| trip → payment（预授权） | 不降级，直接失败并提示「支付服务繁忙，请重试」 |
| dispatch → location（附近司机） | 返回空列表 + 标记 `degraded=true`，转人工派单队列 |

原则：**读操作可以降级返回旧数据，写操作不许降级假装成功。** 写操作降级会造成数据不一致，比报错严重得多。

---

## 5. Resilience4j 熔断与降级

### 5.1 为什么不用 Sentinel

技术栈已定为纯 Spring Cloud（见 00 文档变更记录），熔断统一走 `spring-cloud-starter-circuitbreaker-resilience4j`。代价是没有可视化控制台，收益是规则写在配置文件里、可进 Git、可 review。

### 5.2 三组规则

| 组件 | 作用 | 关键参数 |
|---|---|---|
| CircuitBreaker | 熔断，失败率超阈值直接短路 | `sliding-window-size=20`、`failure-rate-threshold=50`、`wait-duration-in-open-state=10s`、`permitted-number-of-calls-in-half-open-state=5` |
| TimeLimiter | 限时，超时即失败 | `timeout-duration=3s` |
| Bulkhead | 舱壁，限制并发数 | `max-concurrent-calls=20`、`max-wait-duration=100ms` |

三者的分工要说清楚，很多人只配了熔断就以为够了：

- **熔断**解决「下游已经挂了，别再打它」
- **限时**解决「下游没挂但很慢，别把我拖住」
- **舱壁**解决「下游慢的时候，别让它的调用把我所有线程占满」

### 5.3 慢调用也要算失败

只按异常率熔断是不够的：下游返回 200 但耗时 8 秒，异常率是 0，线程却被占满。

必须同时配：

- `slow-call-duration-threshold=2s`
- `slow-call-rate-threshold=60`（慢调用占比超 60% 就熔断）

这一条是「服务没报错但整个系统卡死」的唯一防线。

### 5.4 熔断状态可用性

熔断器的状态必须能被看到，否则线上永远是「不知道为什么突然全好了/全挂了」。

- 暴露 `/actuator/circuitbreakers` 端点
- 状态变更打 WARN 日志（`CLOSED → OPEN`、`OPEN → HALF_OPEN`）
- 阶段 6 在 Grafana 上做一个状态面板

---

## 6. 幂等与一致性

### 6.1 幂等的三种实现（按场景选）

| 方式 | 适用 | 代价 |
|---|---|---|
| **唯一索引**（`uniq_trip_driver`） | 同一订单只能派给同一司机一次 | 最可靠，冲突时抛异常需捕获 |
| **Redis SETNX**（`cf:idem:{key}`） | 接口级去重，如支付回调 | 有 TTL，过期后可能重复 |
| **状态机前置校验** | 状态只能单向流转，非法转移直接拒绝 | 需要状态机设计到位 |

派单场景**三种都要用**：Redis 挡 99% 的重复请求、唯一索引兜底、状态机保证 `已接单` 不能被 `已取消` 覆盖。

### 6.2 分布式事务：不引入 Seata

结论：**用本地消息表 + 定时补偿，不引入 Seata。**

理由：

1. 本项目真正需要跨服务强一致的只有两处：支付扣款与订单状态、派单与订单归属。这两处都能用「状态机 + 幂等 + 补偿」解决，不需要 2PC。
2. Seata 要额外跑一个 TC（事务协调器）服务，本地内存和排查成本都不低，收益在这个规模看不出来。
3. 本地消息表本身就是面试高频考点，讲清楚比堆一个 Seata 更有价值。

### 6.3 本地消息表的三段状态

| 状态 | 含义 | 谁来推进 |
|---|---|---|
| `PENDING` | 业务已提交，消息待发 | 业务事务里一起写 |
| `SENT` | 已投递到 Kafka | 发送成功后更新 |
| `CONFIRMED` | 消费方已处理 | 消费方回调或对账扫描 |

定时任务每 30 秒扫 `PENDING` 且超过 10 秒的记录重新投递，超过 5 次转人工告警表。

### 6.4 必须做的三个故障演练

| 演练 | 操作 | 通过标准 |
|---|---|---|
| 重复派单 | 同一订单并发 100 次派单请求 | 只有 1 个司机被锁定，DB 里 1 条派单记录 |
| MQ 中断 | 停掉 Kafka 30 秒再恢复 | 消息不丢、不重复扣款 |
| 下游变慢 | 给 pricing 加 5 秒延迟 | 熔断在 10 秒内打开，trip 服务 P99 不受影响 |

---

## 7. 配置落位

| 配置 | 文件 |
|---|---|
| Eureka 服务端 | `cityflow-registry/src/main/resources/application.yml` |
| Eureka 客户端公共部分 | 各服务 `application.yml`（或后续抽到 Config Server） |
| Gateway 路由与限流 | `cityflow-gateway/src/main/resources/application.yml` |
| Feign 超时 | 各服务 `application.yml` 的 `spring.cloud.openfeign.client.config` |
| Resilience4j 规则 | 各服务 `application.yml` 的 `resilience4j.*` |

阶段 5 引入 Config Server 后，这些配置迁到配置仓库，本地只留 `spring.config.import`。

---

## 8. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-11-24 | 初版：确立 Eureka/Gateway/Feign/Resilience4j 参数与幂等策略 |
