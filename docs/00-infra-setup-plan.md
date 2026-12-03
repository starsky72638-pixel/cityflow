# CityFlow 基础设施与中间件配置规划

> 文档编号：00
> 适用范围：数据库 / MyBatis / Redis / Kafka / 注册中心的**配置决策与规范**
> 本文不含 Java 业务代码，不含完整 pom.xml，不含 docker-compose.yml（见文档 01）

---

## 0. 这份文档解决什么问题

后续要动的东西很多（11 个模块、4 类中间件、3 套环境），如果不先把规则定死，会出现这些混乱：

- 每个服务的库名、表名、字段名风格不一致，SQL 互相看不懂
- Redis key 随手起名，两小时后自己都想不起来 `driver:1` 是什么
- Kafka topic 建了七八个，没人知道哪个是正式用的
- 连接串里的时区/字符集各写一套，出现时间差 8 小时
- 版本号散落在各处，升级时挨个找

**所以本文件的原则是：先定规则，再写配置。所有后续配置文件都必须能在这里找到依据。**

文末有「变更记录」，规则要改必须先改这里，再改代码。

---

## 1. 版本基线（锁定，不许各模块自己选）

| 组件 | 版本 | 锁定理由 |
|---|---|---|
| JDK | **23** | 本机唯一安装版本；Spring Boot 3.5 官方支持 Java 17–24，在范围内 |
| Spring Boot | **3.5.x**（最新补丁） | 3.x 系列生态成熟，教程与资料最多 |
| Spring Cloud | **2025.0.x**（Northfields，最新 SR） | 官方兼容表：2025.0.x ↔ Boot 3.5.x |
| 构建工具 | Maven 3.9.x | Boot 3.5 要求 3.6.3+ |
| MySQL | **8.0.x** | 稳定、JSON 支持好、8.0 是当前主流 |
| Redis | **7.4.x** | GEO / Bitmap / Lua 全部支持 |
| Kafka | **3.9.x（KRaft 模式）** | 3.3 起 KRaft 生产可用，不再需要 ZooKeeper |
| 注册中心 | **Eureka**（spring-cloud-netflix） | 纯 Spring 官方组件，无需额外容器 |
| 熔断限流 | **Resilience4j** + Gateway `RequestRateLimiter` | 替代 Sentinel，规则可读可版本化 |
| ORM | **MyBatis-Plus 3.5.7+** | 注意 Boot 3 必须用 `mybatis-plus-spring-boot3-starter` |
| 连接池 | HikariCP（Boot 默认） | 无需额外引入 |

**版本号核对方式**（不要凭记忆写版本）：

- Spring Cloud ↔ Boot 对应关系：spring.io/projects/spring-cloud 的 Release Train 兼容表
- Spring Boot 支持的 Java 范围：对应版本文档的 System Requirements 章节
- Maven 依赖真实存在的补丁号：Maven Central 搜索

> 关键约束：**Boot 版本是主导，Cloud 版本跟随**。先定 Boot，再反查 Cloud 列车，不能反过来。

---

## 2. 端口与容器总览

### 2.1 应用端口

| 模块 | 端口 | 阶段 |
|---|---|---|
| cityflow-registry（Eureka） | 8761 | 阶段 2 |
| cityflow-gateway | 8080 | 阶段 2 |
| cityflow-user | 8081 | 阶段 1 |
| cityflow-driver | 8082 | 阶段 1 |
| cityflow-location | 8083 | 阶段 2 |
| cityflow-dispatch | 8084 | 阶段 1 |
| cityflow-trip | 8085 | 阶段 1 |
| cityflow-pricing | 8086 | 阶段 1 |
| cityflow-payment | 8087 | 阶段 3 |
| cityflow-notify | 8088 | 阶段 3 |
| cityflow-risk | 8089 | 阶段 5 |

### 2.2 容器端口

| 容器名 | 镜像 | 端口映射 | 阶段 |
|---|---|---|---|
| `cf-mysql` | mysql:8.0 | 3306:3306 | 1 |
| `cf-redis` | redis:7.4-alpine | 6379:6379 | 2 |
| `cf-kafka` | apache/kafka:3.9.x | 9092:9092 | 4 |
| `cf-kafka-ui` | provectuslabs/kafka-ui | 9000:8080 | 4 |

约定：
- 所有容器名统一 `cf-` 前缀，便于 `docker ps --filter name=cf-` 一把筛出
- **禁止使用 `latest` 标签**，一律写明确版本
- 端口若与本机已有服务冲突，只改宿主机侧（左边那个），容器内侧不动

---

## 3. Docker 规划

### 3.1 磁盘与内存（本机 C 盘紧张，必须照做）

| 项 | 位置 | 原因 |
|---|---|---|
| Docker 镜像存储 | `D:\docker`（Docker Desktop → Settings → Resources → Advanced → Disk image location） | 整套中间件镜像约 6–8 GB，放 C 盘会直接吃掉剩余空间 |
| MySQL 数据卷 | `D:/docker-data/mysql` | 数据文件增长快，且删容器不能丢数据 |
| Redis 数据 | `D:/docker-data/redis` | 开启 AOF 后需要持久化目录 |
| Kafka 数据 | `D:/docker-data/kafka` | 日志段文件，几天就能涨到 GB 级 |

WSL2 内存限制（`C:\Users\<用户>\.wslconfig`，16G 内存机器）：

```ini
[wsl2]
memory=6GB
processors=4
swap=2GB
```

不限制的话 WSL2 默认最多占用一半物理内存，叠加 5 个 JVM 会直接把机器拖死。

### 3.2 单个 JVM 资源上限

每个服务启动参数统一：`-XX:MaxRAMPercentage=60 -XX:+UseG1GC`。

本地同时跑 4–5 个服务时，单个进程堆控制在 256–512MB，否则 OOM 先发生在宿主机。

### 3.3 健康检查

三个容器都必须配 `healthcheck`，否则 compose 的 `depends_on` 只能保证「容器启动」，不能保证「服务可用」。

| 容器 | 检查方式 | 期望 |
|---|---|---|
| MySQL | `mysqladmin ping -h 127.0.0.1` | 输出 `mysqld is alive` |
| Redis | `redis-cli ping` | 输出 `PONG` |
| Kafka | `kafka-broker-api-versions.sh --bootstrap-server localhost:9092` | 正常返回版本信息 |

### 3.4 分阶段启用（重要）

| 阶段 | 只启动 | 理由 |
|---|---|---|
| 1 | mysql | 先把单体主链路跑通，中间件越少越好排查 |
| 2 | + redis | 位置服务需要 GEO |
| 4 | + kafka | 只有到了异步削峰才需要 |
| 6 | + 监控栈 | 上 K8s 前先有可观测性 |

**不要一次性把四个容器全拉起来**：内存不够、端口冲突、启动顺序问题会同时爆发，最后分不清是代码错还是环境错。

---

## 4. MySQL 规划

### 4.1 库与账号

原则：**一个服务一个 schema**（不是一台实例一个库，本机是单实例多 schema）。

| schema | 归属服务 | 说明 |
|---|---|---|
| `cf_user` | user | 乘客、地址、实名 |
| `cf_driver` | driver | 司机、车辆、资质 |
| `cf_trip` | trip | 订单主表、行程、状态流水 |
| `cf_dispatch` | dispatch | 派单记录、派单尝试流水 |
| `cf_pricing` | pricing | 计价规则、价格快照 |
| `cf_payment` | payment | 支付单、钱包流水、对账差异 |
| `cf_risk` | risk | 风控规则、命中记录 |

`location` 服务**不建库**——位置数据只进 Redis + Kafka，这是硬性设计，见文档第 6 节。

账号策略：
- 开发期统一用 `cf_dev` 账号，拥有以上全部 schema 权限（省事）
- 阶段 5 再拆成每服务独立账号、最小权限（练权限隔离）
- **密码不进 Git**：写进根目录 `.env`，`.env` 加入 `.gitignore`，配置里用 `${MYSQL_PASSWORD}` 占位

### 4.2 服务端参数

| 参数 | 值 | 原因 |
|---|---|---|
| `character-set-server` | `utf8mb4` | 支持 emoji、生僻字（司机姓名、地址） |
| `collation-server` | `utf8mb4_0900_ai_ci` | MySQL 8 默认排序规则，性能优于 utf8mb4_general_ci |
| `default-time-zone` | `+08:00` | 时区不统一是「时间差 8 小时」bug 的头号来源 |
| `slow_query_log` | `ON` | 阶段 5 做 SQL 优化必须靠它 |
| `long_query_time` | `0.5` | 本地开发 0.5 秒以上都算慢 |
| `max_connections` | `300` | 默认 151，多服务叠加连接池会打满 |
| `innodb_buffer_pool_size` | `512M` | 容器内不宜过大，给宿主机留余量 |

### 4.3 连接串规范（统一格式，不许各写一套）

```
jdbc:mysql://localhost:3306/cf_trip
  ?useUnicode=true
  &characterEncoding=utf8
  &useSSL=false
  &allowPublicKeyRetrieval=true
  &serverTimezone=Asia/Shanghai
  &rewriteBatchedStatements=true
```

三个易错点：

- `allowPublicKeyRetrieval=true`：MySQL 8 默认 `caching_sha2_password`，不加这个非 SSL 连接会报 `Public Key Retrieval is not allowed`
- `rewriteBatchedStatements=true`：不加则 MyBatis 批量插入退化成逐条 insert，性能差 10 倍以上
- `serverTimezone`：mysql-connector-j 8 里新参数名是 `connectionTimeZone`，旧名仍兼容，统一用旧名以减少歧义

### 4.4 连接池（HikariCP）

| 参数 | 值 | 说明 |
|---|---|---|
| `maximum-pool-size` | 10 | 单服务 10，多服务总和不得超过 `max_connections` |
| `minimum-idle` | 5 | |
| `connection-timeout` | 3000 | 3 秒拿不到连接就快速失败，不要等 30 秒把线程堆死 |
| `max-lifetime` | 1800000 | 30 分钟，小于 MySQL `wait_timeout` |
| `leak-detection-threshold` | 60000 | 本地开启，能抓出忘记关闭的连接 |

### 4.5 表设计统一约定

| 约定 | 规则 |
|---|---|
| 表名 | 全小写 + 下划线，单数（`trip`、`driver_location_log`） |
| 主键 | `id`，BIGINT，**雪花 ID**（MyBatis-Plus `ASSIGN_ID`），不用自增 |
| 通用字段 | `created_at`、`updated_at`、`deleted`、`version` 四件套 |
| 时间类型 | `DATETIME(3)`，不用 `TIMESTAMP`（2038 问题 + 时区隐式转换） |
| 金额 | `DECIMAL(12,2)`，**禁用 float/double** |
| 状态 | `TINYINT` + 代码里定义枚举，禁止存中文 |
| 索引命名 | `idx_字段`、`uniq_字段` |
| 逻辑删除 | `deleted`：0 正常 / 1 删除 |

### 4.6 初始化脚本

| 文件 | 内容 | 执行时机 |
|---|---|---|
| `docs/sql/00-create-schemas.sql` | 建 7 个 schema | 建库时手动执行一次 |
| `docs/sql/01-cf_user.sql` | 各服务建表 | 阶段 1 |
| `docs/sql/99-seed.sql` | 本地测试数据（司机、计价规则） | 阶段 1 后 |

放在 `docs/sql/` 而不是 `src/main/resources`，避免被打进 jar。

---

## 5. MyBatis / MyBatis-Plus 规划

### 5.1 依赖（两个坑）

1. Boot 3 必须用 `mybatis-plus-spring-boot3-starter`，用老的 `mybatis-plus-boot-starter` 会启动失败（jakarta 命名空间问题）
2. 依赖由**根 pom 统一管理版本**，子模块只写 `groupId + artifactId`，不写 `version`

### 5.2 目录与命名

```
cityflow-<svc>/src/main/
├── java/com/cityflow/<svc>/
│   ├── entity/       数据表映射对象（与表名一一对应）
│   ├── mapper/       Mapper 接口，继承 BaseMapper<T>
│   ├── service/      业务逻辑
│   └── controller/   接口层
└── resources/
    ├── application.yml
    └── mapper/       手写 SQL 的 XML，按实体名命名 XxxMapper.xml
```

规则：
- 简单单表 CRUD 用 `BaseMapper`，**不写 XML**
- 多表关联、复杂统计才写 XML，且必须能 `EXPLAIN` 通过
- XML 的 `namespace` 必须是 Mapper 接口全限定名（写错不会报错，只会静默失效）

### 5.3 必须配的 6 项

| 配置项 | 值 | 不配的后果 |
|---|---|---|
| `map-underscore-to-camel-case` | true | `created_at` 映射不到 `createdAt`，字段全 null |
| `mapper-locations` | `classpath*:/mapper/**/*.xml` | XML 不加载，报 `Invalid bound statement` |
| 分页插件 | `MybatisPlusInterceptor` + `PaginationInnerInterceptor(DbType.MYSQL)` | `Page` 查询返回全表数据，分页失效 |
| 逻辑删除 | `logic-delete-field: deleted` | 删除变成物理删除，数据找不回 |
| 自动填充 | `MetaObjectHandler` 填 `createdAt/updatedAt` | 每张表都要手写时间，必然漏 |
| SQL 日志 | `log-impl: StdOutImpl`（仅 local） | 出问题看不到实际执行的 SQL |

> 分页插件和逻辑删除是「配了不生效也不报错」的典型，最容易在联调时才发现。

### 5.4 批量与分页约定

- 批量插入：单次 ≤ 500 条，超过分批，配合 `rewriteBatchedStatements=true`
- 分页：**禁止 `LIMIT 100000, 20` 深分页**，改用游标（`WHERE id > lastId ORDER BY id LIMIT 20`）
- 查询：禁止 `SELECT *`，字段写全；过滤条件下推到 SQL，不许全表捞出后在 Java 里 filter

### 5.5 分库分表：阶段 5 才引入

阶段 1–4 用单库单表。阶段 5 引入 ShardingSphere-JDBC 时：

- `trip`：`city_id` 分 4 库，`trip_id` 取模 8 表
- 分片键必须在所有查询条件里，否则广播全库
- 引入前先记录「改造前 QPS / 慢查询数」，改造后对比，这是要写进简历的数据

---

## 6. Redis 规划

### 6.1 key 命名规范（强制）

格式：`cf:{业务}:{实体}:{标识}`，全小写，冒号分隔，**不用 db 分库**（统一 db0，靠前缀隔离）。

| 用途 | key 示例 | 类型 | TTL |
|---|---|---|---|
| 司机档案缓存 | `cf:driver:profile:{driverId}` | String(JSON) | 30min ± 10% 抖动 |
| 计价规则 | `cf:pricing:rule:{cityId}` | String(JSON) | 10min |
| 附近司机 | `cf:driver:geo:{cityId}` | GEO | 常驻（覆盖写） |
| 司机在线状态 | `cf:driver:online:{cityId}` | Bitmap | 常驻 |
| 派单排队号 | `cf:trip:queue:{cityId}` | ZSet | 5min |
| 幂等去重 | `cf:idem:{bizKey}` | String | 24h |
| 网关限流令牌 | `cf:rate:gw:{api}:{userId}` | String(计数) | 与窗口同长 |
| 空值缓存（防穿透） | `cf:driver:null:{driverId}` | String | 60s |
| 分布式锁 | `cf:lock:driver:{driverId}` | String(NX) | 3s，带看门狗 |

规则：
- 必须带 TTL（除 GEO / Bitmap 这类覆盖写结构）
- TTL 一律加 ±10% 随机抖动，防雪崩
- key 里**不放中文、不放空格**，标识用 ID 而非名称

### 6.2 序列化

| 项 | 选择 | 原因 |
|---|---|---|
| key 序列化 | `StringRedisSerializer` | `JdkSerializationRedisSerializer` 会在 key 里塞二进制乱码，`redis-cli` 看不懂 |
| value 序列化 | `GenericJackson2JsonRedisSerializer` | 存 JSON，可视化工具能直接读，跨语言可解 |
| 模板 | 统一用 `RedisTemplate<String, Object>`，禁止直接用默认 `RedisTemplate` | 默认模板序列化 key 是二进制，调试极痛苦 |

### 6.3 连接池（Lettuce）

需要显式引入 `commons-pool2`，否则连接池配置不生效：

| 参数 | 值 |
|---|---|
| `max-active` | 16 |
| `max-idle` | 8 |
| `min-idle` | 2 |
| `max-wait` | 1000ms |
| `timeout` | 2000ms |

### 6.4 业务用途映射

| 能力 | 落在哪个服务 | 用途 |
|---|---|---|
| GEO | location | `GEOADD` 司机坐标、`GEOSEARCH` 查 3km 内司机 |
| Bitmap | driver | 百万司机在线状态，一位一人，`BITCOUNT` 统计在线数 |
| ZSet | dispatch / trip | 排队号、城市运力热力排行 |
| Lua | gateway / dispatch | 限流令牌桶原子扣减、司机抢占（`SET NX` 不够，多步操作必须 Lua 保原子） |
| Redisson | dispatch | 分布式锁，用看门狗自动续期；不用手写 `SETNX` + 过期 |

### 6.5 禁止事项

- 禁止 `KEYS *`（阻塞整个 Redis），要遍历用 `SCAN`
- 禁止单 key 超过 10KB、集合超过 5000 元素（大 key 会拖慢整个实例）
- 禁止把 Redis 当数据库用（唯一权威数据只放 MySQL）
- 禁止缓存无 TTL 的业务数据

---

## 7. Kafka 规划

### 7.1 KRaft 模式要点

单节点 KRaft（不用 ZooKeeper），三个必须配对的地方：

| 配置 | 值 | 说明 |
|---|---|---|
| `KAFKA_PROCESS_ROLES` | `broker,controller` | 单节点兼任两种角色 |
| `KAFKA_CONTROLLER_QUORUM_VOTERS` | `1@localhost:9093` | 单节点写自己 |
| `KAFKA_ADVERTISED_LISTENERS` | `PLAINTEXT://localhost:9092` | **最容易错的一项** |

坑：`advertised.listeners` 是告诉客户端「你应该连这个地址」。如果写成容器名 `kafka:9092`，宿主机上的 Spring Boot 解析不到，报 `Connection to node -1 could not be established`。应用在宿主机跑就必须写 `localhost`；应用也在容器里才写容器名。

### 7.2 Topic 设计

| topic | 分区（生产） | 分区（本地） | 保留 | key | 用途 |
|---|---|---|---|---|---|
| `cf.location.stream` | 12 | 3 | 2h | driverId | 位置流，吞吐最高、可丢 |
| `cf.trip.event` | 6 | 3 | 7d | tripId | 订单状态事件，**必须保序** |
| `cf.pay.event` | 3 | 1 | 7d | tripId | 支付结果，不可丢 |
| `cf.notify.task` | 3 | 1 | 1d | userId | 通知任务，可重试 |
| `cf.trip.event.DLT` | 3 | 1 | 7d | tripId | 死信，人工排查 |

规则：
- 关键 topic **关闭自动创建**（`auto.create.topics.enable=false`），必须显式建，否则拼错名字会静默生成一个新 topic，消息全丢还查不到
- 分区键决定顺序性：同一 `tripId` 必须落同一分区，否则「已接单」可能被「已取消」覆盖
- 分区数只增不减（Kafka 不支持减分区）

### 7.3 生产端

| 参数 | 值 | 原因 |
|---|---|---|
| `acks` | `all` | 等所有 ISR 确认，防丢 |
| `enable.idempotence` | `true` | 开启幂等生产者，防重试导致重复 |
| `retries` | `2147483647` | 配合幂等，重试到超时为止 |
| `max.in.flight.requests.per.connection` | `5` | 幂等开启后 ≤5 仍能保序 |
| `compression.type` | `lz4` | 位置流压缩收益大 |
| `linger.ms` | `5` | 攒小批，提升吞吐 |
| `batch.size` | `16384` | |

### 7.4 消费端

| 参数 | 值 | 原因 |
|---|---|---|
| `enable.auto.commit` | `false` | 自动提交会在处理失败时丢消息 |
| `ack-mode` | `MANUAL_IMMEDIATE` | 业务处理成功后才提交位点 |
| `max.poll.records` | `200` | 一次拉太多会超过 `max.poll.interval.ms` 触发 rebalance |
| `concurrency` | = 分区数 | 消费者数超过分区数，多出来的会空转 |
| `auto.offset.reset` | `earliest`（本地）/ `latest`（生产） | 本地要能重放 |

### 7.5 消息体约定（统一信封）

每条消息必须是同一个外壳，便于统一做幂等、追踪、重放：

| 字段 | 含义 | 用途 |
|---|---|---|
| `eventId` | 全局唯一（UUID / 雪花） | **幂等键**，消费前查 `cf:idem:{eventId}` |
| `eventType` | 事件类型（`TRIP_CREATED`） | 消费端路由 |
| `occurredAt` | 事件发生时间（毫秒） | 排障、乱序判断 |
| `traceId` | 链路 ID | 串 SkyWalking |
| `version` | 消息结构版本 | 后续加字段时兼容 |
| `payload` | 业务数据 | |

规则：
- 消费幂等靠 `eventId` + Redis `SETNX`（或唯一索引表），**不靠「应该不会重复」的假设**
- 消息体里**不放敏感信息**（手机号、身份证），只放 ID

---

## 8. Spring 配置分层

| 文件 | 内容 | 是否进 Git |
|---|---|---|
| `application.yml` | 服务名、端口、公共参数 | 是 |
| `application-local.yml` | 本地连接地址、SQL 日志、debug 级别 | 是 |
| `application-docker.yml` | 容器内地址（`mysql:3306`） | 是 |
| `application-k8s.yml` | K8s 服务名、探针 | 是 |
| `.env` | 密码、密钥 | **否**（进 .gitignore） |

切换方式：`SPRING_PROFILES_ACTIVE=local`。

规则：
- 配置项层层覆盖，**子模块只覆盖自己需要的**，不复制父配置
- 密码、密钥一律 `${ENV_VAR}` 占位，禁止硬编码
- 每个服务的 `spring.application.name` 必须与模块名一致（`cityflow-trip`），否则 Eureka 里名字对不上，Feign 调不到

---

## 9. 阶段性验收（配完怎么算通了）

| 步骤 | 命令 | 通过标准 |
|---|---|---|
| MySQL 起来 | `docker exec -it cf-mysql mysqladmin ping -h 127.0.0.1 -uroot -p` | `mysqld is alive` |
| 字符集时区 | `docker exec -it cf-mysql mysql -uroot -p -e "select @@character_set_server, @@time_zone"` | `utf8mb4` / `+08:00` |
| 建库成功 | `docker exec -it cf-mysql mysql -uroot -p -e "show databases"` | 出现 7 个 `cf_*` |
| Redis 通 | `docker exec -it cf-redis redis-cli ping` | `PONG` |
| Redis 序列化 | `docker exec -it cf-redis redis-cli keys 'cf:*'` | key 是可读字符串，不是二进制乱码 |
| Kafka 通 | `docker exec -it cf-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list` | 列出已建 topic |
| 生产者通 | 用 `kafka-console-producer.sh` 发一条 | 消费者能收到 |
| 应用连库 | 启动一个服务，看日志 | 无 `Communications link failure` |

---

## 10. 已知坑清单（踩到时直接查这里）

| 现象 | 原因 | 处理 |
|---|---|---|
| `Public Key Retrieval is not allowed` | MySQL 8 认证插件 + 无 SSL | 连接串加 `allowPublicKeyRetrieval=true` |
| 时间差 8 小时 | 容器时区、连接时区、JVM 时区三者不一致 | 三处统一 `Asia/Shanghai` |
| 批量插入慢 10 倍 | 缺 `rewriteBatchedStatements=true` | 加进连接串 |
| `Invalid bound statement` | `mapper-locations` 路径错 / namespace 写错 | 核对 `classpath*:/mapper/**/*.xml` |
| 分页返回全表 | 没装 `PaginationInnerInterceptor` | 注册拦截器 |
| Redis key 是乱码 | 用了默认 `RedisTemplate` | 换 `StringRedisSerializer` |
| Lombok `cannot find symbol` | JDK 23 默认不跑注解处理器 | pom 加 `<proc>full</proc>` + Lombok ≥1.18.36 + IDEA 勾选 Enable annotation processing |
| Kafka `Connection to node -1 could not be established` | `advertised.listeners` 写的是容器名 | 宿主机跑应用就写 `localhost:9092` |
| 服务注册上了但 Feign 调不到 | Eureka 默认 30s 拉取 + 自我保护 | 本地把 `registry-fetch-interval-seconds` 调到 5，关自我保护 |
| `max_connections` 打满 | 多服务 × 连接池 10 | 提高 `max_connections` 或降池大小 |

---

## 11. 文档地图

四份规划文档按「启用阶段」拆分，**阶段 1 只需要读 00，不要被后面的内容干扰**。

| 编号 | 文件 | 启用阶段 | 覆盖内容 |
|---|---|---|---|
| 00 | `docs/00-infra-setup-plan.md`（本文） | 1 | 版本基线、端口、Docker 卷、MySQL、MyBatis、Redis、Kafka |
| 01 | `docs/01-service-governance.md` | 2 | Eureka、Gateway 路由与限流、Feign 超时、Resilience4j、幂等与一致性 |
| 02 | `docs/02-observability.md` | 1 埋点 / 6 完整 | Actuator、业务指标、SkyWalking、日志规范、告警阈值 |
| 03 | `docs/03-deploy-k8s.md` | 1 规范 / 6 清单 | 镜像与 tag、JVM 档位、K8s 资源与探针、优雅停机、CI |

尚未编写（到对应阶段再写，避免提前写空想配置）：

| 文件 | 触发时机 |
|---|---|
| `docker-compose.yml` | 阶段 1（下一步） |
| `pom.xml`（根） | 阶段 1（下一步） |
| `docs/sql/*.sql` | 阶段 1 |
| `docs/04-trip-state-machine.md` | 阶段 1（写订单状态机前） |

> 规则：新文档必须在本表登记，否则视为不存在。文档超过 300 行必须拆分。

---

## 12. 变更记录

| 日期 | 变更 | 原因 |
|---|---|---|
| 2026-11-24 | 初版 | 确立版本基线、命名规范、端口与 Topic 规划 |
| 2026-11-24 | Nacos → Eureka / Sentinel → Resilience4j | 技术栈确定为纯 Spring Cloud，不使用 Spring Cloud Alibaba |
| 2026-11-24 | 新增 01/02/03 三份文档，扩为四份文档体系 | 原文档只覆盖中间件数据侧，缺服务治理、可观测性、部署编排；一次性并入会使 00 超过 800 行 |
