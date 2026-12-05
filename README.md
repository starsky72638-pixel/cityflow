# CityFlow · 网约车微服务系统

一套按生产思路拆分的网约车后端：5 个微服务 + 3 个独立库，覆盖订单状态机、并发防重、服务治理、缓存、消息削峰与流量控制。

所有性能数字都来自本仓库 `cityflow-trip/src/main/java/com/cityflow/trip/loadtest/HttpLoadTest.java` 的实测，不是估算。

## 实测数据

单机环境（16 核 / 16GB，客户端与服务端同机，数值偏保守）。

| 场景 | 吞吐 | P99 | 瓶颈定位 |
|---|---|---|---|
| 订单查询 `GET /trips/{id}` | 8,134 QPS | 398ms | Hikari 连接池 10 条，等待线程峰值 135 |
| 订单查询（连接池调至 30） | **9,750 QPS** | 405ms | CPU 61%，转移到计算侧 |
| 下单 `POST /trips` | 1,840 QPS | 1,019ms | 连接池与 Tomcat 线程双满 |
| 位置上报（同步落库） | 1,568 QPS | 1,031ms | 每请求一次 DB 往返 |
| 位置上报（异步削峰） | **12,920 QPS** | 329ms | 接口只投递 Kafka，立即返回 202 |
| 位置落库（批量写优化前） | 458 行/秒 | — | 每条一次 SELECT + 一次 INSERT |
| 位置落库（批量写优化后） | **4,821 行/秒** | — | 一次 `selectBatchIds` + 一次多行 `INSERT IGNORE` |

连接池从 10 调到 30 的直接证据：Hikari 等待线程峰值 **135 → 0**，活跃连接仅 16。

限流的保护效果：客户端 2,563 QPS 冲击下，后端稳定接收 1,691 QPS，429 拒绝 27.5%，下游 Tomcat 忙线程占比 **84% → 4.5%**。

## 架构

```mermaid
flowchart LR
    C[客户端] --> G[gateway :8080<br/>路由 + 令牌桶限流 + 统一错误]
    G -->|lb://cityflow-trip| T[trip :8085<br/>订单状态机 / 派单编排]
    G -->|lb://cityflow-driver| D[driver :8082<br/>司机 / 位置上报]
    T -->|Feign + 熔断降级| P[pricing :8086<br/>计价规则]
    T -->|Feign| D
    T -->|trip-event| K[(Kafka)]
    D -->|driver-location| K
    T --- R[(Redis)]
    D --- R
    P --- R
    T --- M[(MySQL cf_trip)]
    D --- M2[(MySQL cf_driver)]
    P --- M3[(MySQL cf_pricing)]
    T -.注册/发现.-> E[registry :8761 Eureka]
    D -.-> E
    P -.-> E
    G -.-> E
```

## 技术栈

JDK 23（虚拟线程）· Spring Boot 3.5.6 · Spring Cloud 2025.0 · Eureka · Spring Cloud Gateway（WebFlux）· OpenFeign · Resilience4j · MyBatis-Plus · MySQL 8 · Redis 7.4 · Kafka 3.9（KRaft）· Docker Compose

## 关键设计

| 问题 | 做法 | 为什么 |
|---|---|---|
| 订单状态非法流转 | 显式状态机 + 合法迁移表，非法流转直接拒绝 | 状态散落在各接口里判断，迟早漏一个分支 |
| 并发重复下单/重复接单 | 数据库乐观锁（`version`）+ 唯一索引兜底 | 先查后改在并发下必然超卖，让数据库做最终裁决 |
| 订单超时自动取消 | Redis ZSet 存到期时间 + 扫描器批量取 | 全表轮询会随订单量线性劣化 |
| 附近司机召回 | Redis GEO，按经纬度半径查询 | `WHERE distance < x` 无法走索引，数据量一大就全表扫 |
| 计价规则读多写少 | Cache Aside + 互斥锁重建 | 只加缓存不加锁，热点 key 失效瞬间会击穿到 DB |
| 位置上报高峰 | 双入口：同步返回 200 / 异步投递 Kafka 返回 202 | 削峰的本质是把「用户等待」换成「队列等待」，前提是业务能接受最终一致 |
| 消费端写入太慢 | 批量拉取 + 一次批量 SELECT + 每城市一次 GEOADD + 一次多行 INSERT | 单条消费的时间几乎全花在往返上，批量后往返次数降两个数量级 |
| 消息重复投递 | 消费端幂等表 + `(driver_id, reported_at)` 唯一索引 + `INSERT IGNORE` | Kafka 是至少一次语义，幂等必须由消费端保证 |
| 下游故障扩散 | Feign + Resilience4j 熔断，读操作降级返回缓存值，写操作快速失败 | 读能容忍旧数据，写不能凭空成功，降级策略必须分读写 |
| 入口流量失控 | Redis + Lua 令牌桶，按「用户 ID 优先、降级 IP」分桶 | 读-判断-写三步不是原子的，高并发下会超发；Lua 在 Redis 内单线程执行 |
| 下游服务不可用 | 网关统一返回 503 JSON，而不是 Netty 堆栈 | 前端需要可解析的错误结构，堆栈只对开发有意义 |

## 模块与端口

| 模块 | 端口 | 职责 |
|---|---|---|
| `cityflow-registry` | 8761 | Eureka 注册中心 |
| `cityflow-gateway` | 8080 | 统一入口、路由、限流、错误格式 |
| `cityflow-trip` | 8085 | 订单、派单编排、状态机、Kafka 生产与消费 |
| `cityflow-driver` | 8082 | 司机信息、GEO 召回、位置上报与归档 |
| `cityflow-pricing` | 8086 | 计价规则与报价 |
| `cityflow-app` | — | 阶段 1 的历史单体，仅作拆分前对照，不参与运行 |

## 快速开始

前置：JDK 23、Maven、Docker Desktop、本机 MySQL 8（建好 `cf_trip` / `cf_driver` / `cf_pricing` 三个库并执行 `docs/sql/` 下的脚本）。

```bash
# 1. 打包（根目录）
mvn clean package -DskipTests

# 2. 构建镜像
docker build -t cityflow/registry:dev cityflow-registry
docker build -t cityflow/trip:dev     cityflow-trip
docker build -t cityflow/driver:dev   cityflow-driver
docker build -t cityflow/pricing:dev  cityflow-pricing
docker build -t cityflow/gateway:dev  cityflow-gateway

# 3. 起全栈（含 Redis、Kafka、topic 初始化）
docker compose up -d

# 4. 验证
curl http://localhost:8080/api/drivers/2001
```

也可以在 IDE 里分别启动 5 个 `*Application`，配置项都带默认值，无需额外设置。

## 配置

所有环境相关的地址（MySQL / Redis / Kafka / Eureka）都通过环境变量注入，代码里不硬编码：

```
MYSQL_HOST  MYSQL_PORT  MYSQL_USER  MYSQL_PASSWORD
REDIS_HOST  REDIS_PORT
KAFKA_SERVERS
EUREKA_HOST  EUREKA_PORT
```

配置文件里的默认值（如 `password: ${MYSQL_PASSWORD:******}`）仅用于本地开发，生产环境应由 Secret 或环境变量覆盖。

## 文档

- `docs/01-service-governance.md` — 服务治理设计（限流、熔断、超时）
- `docs/02-observability.md` — 可观测性方案
- `docs/03-deploy-k8s.md` — K8s 部署设计
- `docs/04-cloud-native-plan.md` — 云原生改造路线与踩坑记录
- `docs/sql/` — 建库建表与初始化脚本
- `docs/http/` — 各阶段接口调试用例

## Roadmap

- [x] 单体 → 微服务拆分
- [x] Redis 三种场景（GEO / 缓存 / ZSet 延迟队列）
- [x] Kafka 双消费组 + 幂等消费 + 异步削峰
- [x] 熔断降级、并发压测、连接池调优、批量写优化
- [x] 网关令牌桶限流 + 统一错误格式
- [x] Docker 镜像化 + Compose 编排
- [x] Kubernetes 部署（5 个服务 + Service 发现 + 三类探针 + 资源限制）
- [x] HPA 自动扩缩容（压测时副本 1 → 3）与零中断滚动更新
- [ ] Prometheus + Grafana 监控面板
