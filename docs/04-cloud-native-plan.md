# CityFlow 云原生改造规划

> 编写时间：2026-12-01
> 前置文档：00-infra-setup-plan.md、02-observability.md、03-deploy-k8s.md
> 与 03 的关系：03 定的是「规范」（镜像命名、JVM 档位），本文定的是「顺序和验收」。
> 03 明确说不写 YAML，本文不推翻它，只补上「什么时候写、写到什么程度」。

---

## 0. 先明确目标与非目标

### 目标

1. 6 个服务能一条命令在单机起来（docker compose）
2. 同一批镜像能跑进 K8s，具备探针、资源限制、滚动更新、水平扩缩
3. 每一步都有可复现的验收命令，不是"看起来跑起来了"

### 非目标（明确不做，避免无限扩张）

| 不做 | 理由 |
|---|---|
| 上公网云（阿里云/腾讯云） | 要花钱，且本地 K8s 能演示的它都能演示 |
| 建私有镜像仓库（Harbor） | 本地 `docker build` 直接可用，加仓库只增加故障点 |
| 服务网格（Istio / Linkerd） | 6 个服务的规模用不上，装了只会拖慢启动、吃光内存 |
| 去 Eureka 换 K8s Service | 改动跨 6 个模块，收益只是"更云原生"，性价比低。留作可选进阶 |
| GitOps（ArgoCD / Flux） | 单机 K8s 上加一层同步器，调试成本大于收益 |

---

## 1. 现状盘点

| 项 | 状态 | 说明 |
|---|---|---|
| 模块数 | 6 | registry / driver / trip / pricing / gateway / app |
| Dockerfile | **0 个** | 全部缺失 |
| docker-compose | **无** | 中间件靠手动 `docker run` |
| 镜像仓库 | 无 | 本地构建本地用 |
| K8s 清单 | 无 | docs/03 只有规范 |
| MySQL | **本机 mysqld 服务** | 不是容器，3306 |
| Redis | 容器 `cf-redis` | 6379 |
| Kafka | 容器 `cf-kafka` | 9092，KRaft 单节点 |
| 配置方式 | **全部硬编码 localhost** | 容器化第一道坎，见 §3.1 |
| JDK | 23（非 LTS） | 基础镜像选择受影响，见 §5.3 |

---

## 2. 硬约束（决定方案形态，不是可以绕过的偏好）

### 2.1 C 盘只剩 17~18 GB

Docker Desktop 的虚拟磁盘默认在 C 盘。K8s 节点镜像 + 6 个服务镜像 + 中间件，保守估计 **6~10 GB**。

**必须先做**：把 Docker Desktop 的磁盘位置迁到 D 盘
（Settings → Resources → Advanced → Disk image location）。
不迁的话，阶段 D 大概率在拉镜像时磁盘写满，而且写满后 Docker 会进入异常状态，排查很费时间。

### 2.2 `wsl.exe` 被安全策略屏蔽

Docker Desktop 在 Windows 上有两种后端：WSL2 和 Hyper-V。WSL 命令被禁不代表 Docker 不能用——如果 Docker 当前能正常跑容器（现在能），说明它走的是可用的那条路。

**待确认（阶段 A 第一件事）**：

```powershell
docker version
kubectl version --client
docker info | Select-String "Operating System|Kernel|Storage Driver"
```

如果 `docker info` 里 `Operating System` 是 `Docker Desktop` 且能正常跑，那 K8s 大概率也能启用（Docker Desktop 自带单节点 K8s）。
如果 Docker Desktop 的 Kubernetes 启不来，备选是 **kind**（Kubernetes in Docker，只需要 Docker，不需要 WSL 命令）。

### 2.3 MySQL 在本机，不在容器里

这是最影响方案的约束。三条路：

| 方案 | 做法 | 代价 | 结论 |
|---|---|---|---|
| A. 留宿主机 | 容器里连 `host.docker.internal:3306` | 换了机器要改配置 | **阶段 A/B 采用** |
| B. MySQL 进 compose | 加 mysql 服务 + 导入 7 个库 | 数据迁移、C 盘再占 1~2 GB | 阶段 B 可选 |
| C. K8s StatefulSet + PV | 完整云原生数据库 | 单机 K8s 的 PV 是个坑，MySQL 起不来很难查 | **不做** |

**推荐路线：A → B（可选）→ C 不做。**

理由：真实生产环境的 MySQL 也不在 K8s 里，用的是云数据库（RDS）。把 MySQL 当成"外部托管服务"，反而是更接近生产的做法，而且省掉一堆 PV 调试时间。

---

## 3. 阶段划分

每个阶段都有**明确的验收命令**，跑不通不进下一阶段。

### 阶段 A：配置外部化 + 单服务镜像（核心工作量在这里）

**这一阶段看着不起眼，但它决定后面所有阶段的成败。**

#### A1. 配置外部化（6 个服务都要改）

现在所有 yml 里写的是 `localhost:3306`、`localhost:6379`、`localhost:9092`、`localhost:8761`。容器里的 `localhost` 指容器自己，不改必挂。

改法（每个服务统一）：

```yaml
spring:
  datasource:
    url: jdbc:mysql://${MYSQL_HOST:localhost}:${MYSQL_PORT:3306}/cf_trip?...
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
  kafka:
    bootstrap-servers: ${KAFKA_SERVERS:localhost:9092}

eureka:
  client:
    service-url:
      defaultZone: http://${EUREKA_HOST:localhost}:8761/eureka/
```

`${VAR:默认值}` 的写法保证**本地 IDEA 直接跑不受影响**，只有给了环境变量才覆盖。这样不需要引入 profile，也不会破坏现有开发流程。

涉及文件（每个模块的 `application.yml`）：

| 模块 | 要外部化的项 |
|---|---|
| registry | 无（它是被连的一方） |
| driver | MySQL、Redis、Kafka、Eureka |
| trip | MySQL、Eureka（+ Feign 目标）、Kafka |
| pricing | MySQL、Redis、Eureka |
| gateway | Redis、Eureka |

#### A2. 统一 Dockerfile 模板

放在项目根，6 份，只有 `JAR` 和 `PORT` 两个变量不同：

```dockerfile
FROM eclipse-temurin:23-jre
ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone
WORKDIR /app
COPY target/*.jar app.jar
USER 1000
EXPOSE 8080
ENTRYPOINT ["java", \
  "-XX:MaxRAMPercentage=60", "-XX:+UseG1GC", \
  "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=/tmp", \
  "-Xlog:gc*:stdout:time", \
  "-jar", "app.jar"]
```

配套 `.dockerignore`（06 文档 §1.3 已列，这里落地）：

```
target/
.git/
.idea/
docs/
*.md
*.iml
```

#### A3. 逐个验证

```powershell
# 先确认基础镜像存在，不存在整个方案要换（见 §5.3）
docker pull eclipse-temurin:23-jre

# 打包
mvn -q clean package -DskipTests

# 构建（以 driver 为例）
docker build -t cityflow/driver:a1b2c3d -f cityflow-driver/Dockerfile .

# 运行（连宿主机 MySQL）
docker run --rm -e MYSQL_HOST=host.docker.internal -p 8082:8082 cityflow/driver:a1b2c3d
```

**验收判据**：`curl http://localhost:8082/actuator/health` 返回 `{"status":"UP"}`，且日志里能连上 MySQL 和 Redis。

预估：3~4 小时（配置改造占一半，剩下是构建和排错）。

---

### 阶段 B：docker compose 单机编排

#### 做什么

一份 `docker-compose.yml`，把 6 个服务串起来：

- 自定义网络 `cityflow-net`
- 服务名即主机名（`cityflow-registry`、`cityflow-driver`…），环境变量指向服务名
- `depends_on` + `healthcheck` 保证启动顺序（registry 先就绪）
- 中间件：Redis / Kafka 可以留现有容器，也可以纳入 compose 统一管理
- MySQL：走 `host.docker.internal`

关键点：**Kafka 的 advertise 地址**。容器内连 Kafka 时，bootstrap 返回的是 broker 对外宣告的地址，如果宣告的是 `localhost:9092`，容器内会连自己。要么改 Kafka 的 `KAFKA_ADVERTISED_LISTENERS`，要么加一个内部 listener。

#### 验收判据

```powershell
docker compose up -d
docker compose ps          # 6 个服务全 Up (healthy)
curl http://localhost:8080/api/drivers/2001   # 经网关调通
```

预估：2~3 小时（Kafka 网络那一步最容易卡）。

#### 实施结果（2026-12-02 完成）

`docker-compose.yml` 实际编排 7 个服务：`redis` / `kafka` / `kafka-init` / `registry` / `pricing` / `driver` / `trip` / `gateway`。

验收全部通过：

| 判据 | 实测 |
|---|---|
| 容器状态 | 7 个全 Up，redis / kafka / registry 为 healthy |
| topic 分区数 | `driver-location` PartitionCount=3，ReplicationFactor=1 |
| 网关调通 | `GET /api/drivers/2001` → 200 |
| 异步入口 | `POST /api/drivers/2001/location/async` → 202 |
| Kafka 入队 | `driver-location:0:3` |
| 端到端消费 | 消费组分区 0 `CURRENT-OFFSET=3 / LOG-END-OFFSET=3 / LAG=0` |
| 服务发现 | Eureka `UP_4_`，`hostName` 为服务名而非容器 IP |

#### 踩坑记录：KRaft 的 0.0.0.0 校验

**现象**：Kafka 容器启动即 `exited(1)`，报

```
requirement failed: advertised.listeners cannot use the nonroutable meta-address 0.0.0.0
```

但 `docker cp` 出来的 `server.properties` 里 `advertised.listeners` 明明是
`INTERNAL://kafka:9093,EXTERNAL://localhost:9092`，看不出 0.0.0.0 从哪来。

**两条错误排查路径**（都已验证不成立，不要重走）：

1. 猜「9092 被旧 cf-kafka 占用」→ `docker ps` 过滤 9092 为空，端口没冲突
2. 猜「容器 hostname 是随机 ID，`kafka` 解析不到，退化成通配地址」→ 加了 `hostname: kafka` 后报错完全不变

**真正根因**：`KAFKA_LISTENERS` 里的 `CONTROLLER://0.0.0.0:9094`。

KRaft 在格式化阶段（`StorageTool`）会把**所有** listener 的对外端点汇总后校验：
INTERNAL / EXTERNAL 被 `KAFKA_ADVERTISED_LISTENERS` 显式覆盖，不暴露 0.0.0.0；
而 CONTROLLER 没有对应的覆盖项，直接回落成 `listeners` 里的原始值 `0.0.0.0`，
命中校验后拒绝启动。

**修法（三处，缺一不可）**：

```yaml
KAFKA_LISTENERS: INTERNAL://kafka:9093,CONTROLLER://127.0.0.1:9094,EXTERNAL://kafka:9092
KAFKA_CONTROLLER_QUORUM_VOTERS: 1@127.0.0.1:9094
healthcheck: --bootstrap-server kafka:9093      # 不能探 localhost:9092
```

第三处是连带影响：EXTERNAL 端口不再绑在回环地址上，探 `127.0.0.1:9092` 永远连不通，
`healthcheck` 一直失败，`kafka-init` 就永远不会启动。必须改探 INTERNAL。

`hostname: kafka` 仍要保留——INTERNAL / EXTERNAL 绑在这个主机名上，容器内得能自解析。

#### 遗留优化项（合并到阶段 E 一起做）

`Dockerfile` 里 `-Xlog:gc*:stdout:time` 的星号把 GC 内部阶段全部打开，一次回收吐二十行，
`docker compose logs driver` 的窗口会被 GC 日志占满，业务日志被挤出去。
降级成 `-Xlog:gc:stdout:time`（每次回收只打一行摘要）即可，日志量差一个数量级。
留到阶段 E 调堆参数、探针参数时一起改，避免现在为一行日志重建 5 个镜像。

---

### 阶段 C：镜像瘦身与安全（可选，但简历上好看）

- 基础镜像从 `jre` 换 `jre-alpine`（如果 23 有 alpine 变体）
- 分层：`COPY --chown=1000:1000`
- 检查：`docker images | Select-String cityflow`，单个镜像应 < 350MB
- 扫一遍：`docker scout cves cityflow/trip:xxx`（有则用，没有跳过）

判据：镜像体积下降，`docker run --user 1000` 能正常启动。

预估：1 小时。

---

### 阶段 D：K8s 最小可运行

#### 做什么

一个 namespace `cityflow`，6 组 `Deployment + Service`：

| 资源 | 数量 | 说明 |
|---|---|---|
| Namespace | 1 | `cityflow` |
| ConfigMap | 1~2 | 公共配置（Eureka 地址、Kafka 地址） |
| Secret | 1 | MySQL 密码（**绝对不写进 ConfigMap**） |
| Deployment | 6 | 每服务一个，`replicas: 1` 起步 |
| Service | 6 | ClusterIP，名字必须和 Eureka 注册名对齐 |
| Ingress | 1 | 可选，用 NodePort 先跑通 |

**关键点**：K8s 里 Service 名就是 DNS 名。`cityflow-registry` 这个 Service 建好之后，`http://cityflow-registry:8761/eureka/` 在集群内可直接解析，环境变量就填这个。

#### 配置剥离：application.yml 不进镜像（必做）

当前 `application.yml` 被 mvn 打进 `BOOT-INF/classes/`，镜像一旦构建，改一行 Hikari 连接数都要
重新打包 → 重建镜像 → 重新部署。这是「没有配置中心」的真实代价，也是唯一值得补的缺口。

K8s 的解法是把配置从镜像里剥出来：

1. `Dockerfile` 的启动参数加 `--spring.config.additional-location=file:/app/config/`
   （是 additional 不是 config，不覆盖 jar 内默认值，只做追加，本地 IDEA 运行不受影响）
2. `Deployment` 把 ConfigMap 挂到 `/app/config/`
3. 改配置 = `kubectl -n cityflow edit configmap cityflow-config` + `kubectl rollout restart`

收益：同一个镜像可以跑多套环境，镜像里不含任何环境相关信息（12-factor 的 config 原则）。

**明确不引 Nacos / Apollo**：为了一块界面换掉 Eureka 属于重构（6 个模块的 pom、
启动类、`application.yml` 全要动），而 ConfigMap 已经覆盖「配置脱离镜像」这个核心诉求。
生产环境的主流做法也是 ConfigMap + Secret，不是「在 K8s 上再跑一套 Nacos」。

#### 验收判据

```powershell
kubectl -n cityflow get pods          # 6 个全 Running
kubectl -n cityflow get svc
kubectl -n cityflow logs deploy/cityflow-gateway --tail=50
# 集群内验证
kubectl -n cityflow run curl --rm -it --image=curlimages/curl -- \
  curl -s http://cityflow-gateway:8080/api/drivers/2001
```

预估：3~4 小时（第一次写 YAML 会反复改，正常）。

#### 实施结果（2026-12-04 完成）

集群：Docker Desktop 内置 K8s **v1.34.3，但底层是 kind 单节点**（不是旧版的 kubeadm），
节点名 `desktop-control-plane`。

清单共 7 个文件：`k8s/00-namespace.yaml`、`01-configmap.yaml`、`10-registry.yaml`、
`20-pricing.yaml`、`30-driver.yaml`、`40-trip.yaml`、`50-gateway.yaml`。
MySQL 密码用 `kubectl create secret` 命令行注入，不落文件。

验收结果：

| 判据 | 实测 |
|---|---|
| 5 个 Pod | 全部 `1/1 Running` |
| 服务发现 | CoreDNS 解析 `cityflow-pricing.cityflow.svc.cluster.local` → 10.96.132.169 |
| 网关链路 | `curl localhost:8080/api/drivers/2001` → **200** |
| 异步削峰 | `POST /location/async` → **202** |
| Kafka 消费 | `bootstrap.servers=[192.168.65.254:9095]`，`LAG=0` |

#### 三个与 compose 阶段不同的坑

**1. kind 集群的 Pod 访问不到宿主机，`host.docker.internal` 不可用**

kind 节点的 `/etc/hosts` 里只有它自己，没有 Docker Desktop 注入的那条别名；
Pod 的 hosts 又由 kubelet 生成，也拿不到。必须直接用宿主内部地址：

```yaml
MYSQL_HOST: "192.168.65.254"
REDIS_HOST: "192.168.65.254"
```

**注意用 IPv4**：`docker run --rm alpine getent hosts host.docker.internal` 返回的是
`fdc4:f303:9324::254`（IPv6），IPv6 字面量写进 JDBC URL 必须加方括号，容易出错。
实测 `192.168.65.254:3306` 可达。换机器或重置 Docker 网络后该 IP 会变。

**2. Kafka 需要第三个 listener，专门给 Pod 用**

compose 阶段的两个 listener 都不行：

- `EXTERNAL://localhost:9092` 宣告 localhost，Pod 会连自己
- `INTERNAL://kafka:9093` 宣告 kafka，这个名字只在 compose 网络内可解析，kind 节点解析不到

解：加 `K8S://kafka:9095`，宣告 `192.168.65.254:9095`：

```yaml
KAFKA_LISTENERS: INTERNAL://kafka:9093,CONTROLLER://127.0.0.1:9094,EXTERNAL://kafka:9092,K8S://kafka:9095
KAFKA_ADVERTISED_LISTENERS: INTERNAL://kafka:9093,EXTERNAL://localhost:9092,K8S://192.168.65.254:9095
ports: ["9092:9092", "9095:9095"]
```

**3. NodePort 在 Docker Desktop 的 kind 集群里不映射到宿主机**

`Service type: NodePort` 建好后 `PORT(S)` 正确显示 `8080:30080/TCP`，但宿主机
`curl localhost:30080` 返回 `000`（TCP 都建不起来）。原因是 kind 需要
`extraPortMappings` 才能把节点端口映射出来，而 Docker Desktop 创建集群时没有配。

验证阶段用 `kubectl port-forward svc/cityflow-gateway 8080:8080` 替代。
生产环境对应的是 Ingress 或云厂商 LoadBalancer，不是 NodePort。

#### 与阶段 E 的衔接

探针目前统一用 `/actuator/health`（registry 的 yml 里没有 management 段，
`/health/liveness` 需要 probes 显式启用）。阶段 E 要做的是：

- 拆分 liveness / readiness，语义不同（存活 vs 可接流量）
- 按实测启动耗时校准 `initialDelaySeconds`
- 加 HPA 与滚动更新策略

#### 阶段 E 实施结果（2026-12-05 完成）

**1. 探针拆分：从「重启放大器」改成正确的三层语义**

起因是一次真实的故障：重启电脑后 compose 里的 Redis 没起，5 个服务的
`/actuator/health` 全部返回 503，liveness 判定失败，kubelet 发 SIGTERM
（Exit Code 143），5 个容器同时进 CrashLoopBackOff。

根因不是配置错误，是**探针用法错误**：liveness 检查了外部依赖。
Redis 抖动 10 秒被放大成 3 分钟的全局故障。

改法：

| 服务 | startup | liveness | readiness |
|---|---|---|---|
| registry | `/actuator/health` | `/actuator/health` | `/actuator/health` |
| pricing / driver / trip / gateway | `/health/liveness` | `/health/liveness` | `/health/readiness` |

registry 特殊：它的 yml 里没有 management 段，没有 probes 端点；但它不依赖
任何外部组件，用 `/actuator/health` 做 liveness 是安全的。

验证（故障注入）：`docker stop cityflow-redis-1` 后等 30 秒，
5 个 Pod 仍 `1/1 Running`、`RESTARTS` 保持 0；恢复 Redis 后自动正常。
对比改造前：同样的操作会让 5 个容器同时重启。

**2. startupProbe 解决「启动慢被误杀」**

`periodSeconds: 5, failureThreshold: 60` 给足 5 分钟启动窗口，
启动成功后 liveness 才接管。副作用是启动更快——新 Pod 从创建到 `1/1`
只要 15~26 秒（以前要等满 `initialDelaySeconds`）。

**3. HPA：实测副本 1 → 3**

metrics-server 需要三个额外条件（都容易漏）：

- RBAC 里要有 `RoleBinding` 到内置的 `extension-apiserver-authentication-reader`
  （否则 panic：`configmaps "extension-apiserver-authentication" is forbidden`）
- 要有 `ClusterRoleBinding` 到 `system:auth-delegator`
- 要有独立的 `APIService` 对象（否则 `kubectl top` 报 `Metrics API not available`，
  即使 Pod 是 Running）

镜像用阿里云 `registry.cn-hangzhou.aliyuncs.com/google_containers/metrics-server:v0.7.2`
拉取后 `ctr -n k8s.io images import` 导入 kind 节点
（`docker cp` 到 `/tmp` 会失败，要复制到 `/root`）。

实测数据（gateway，requests.cpu=200m，目标 70%）：

| 时刻 | CPU | 副本 |
|---|---|---|
| 0~75s | 1~3% | 1 |
| 105s | 400% | 1 |
| 2m | 499% | 2 |
| 2m15s | 500% | 3 |
| 2m45s | 6% | 3（压测结束） |
| 3m46s | 3% | 2（缩容开始） |

CPU 400% 不是 bug：分母是 requests（200m），400% = 实际 800m。

**4. 零中断滚动更新**

```yaml
strategy:
  rollingUpdate:
    maxSurge: 1
    maxUnavailable: 0
```

默认策略 25%/25% 在 `replicas: 1` 时等于「先删后起」，会有一段无可用实例。

配合优雅停机：

```yaml
terminationGracePeriodSeconds: 30
lifecycle:
  preStop:
    exec:
      command: ["sh", "-c", "sleep 5"]
```

`preStop` 那 5 秒是必要的：Pod 删除时「从 Endpoints 摘除」和「发 SIGTERM」
是并行的，不是先摘后停；立刻 SIGTERM 会让 kube-proxy 还没更新规则时
仍有请求打到正在退出的 Pod。

实测更替顺序：新 Pod `1/1` 之后旧 Pod 才 `Terminating`，无空窗。

**已知限制**：严格验证「零 5xx」需要 Ingress 或 LoadBalancer 把流量分散到多个
Pod；`kubectl port-forward` 只绑单个 Pod，滚动时通道直接断，得到的是
`000`（连接失败）而不是 5xx，属于测试手段的限制。

**5. 遗留项**

- `/health/readiness` 默认只含 `readinessState`，不检查 db/redis。
  要让它真正反映依赖，需在 yml 加
  `management.endpoint.health.group.readiness.include: readinessState,db,redis,discoveryComposite`。
  注意 gateway 不应包含 redis——它的限流设计是「Redis 挂了放行」，
  readiness 若查 redis 会导致 Redis 一挂网关就摘流量，比降级放行更糟。
- Dockerfile 的 `-Xlog:gc*` 应降级为 `-Xlog:gc`，否则业务日志被 GC 淹没。

---

### 阶段 E：K8s 生产特性

这一步才是"云原生"的核心，前面只是"能跑"。

| 项 | 做法 | 判据 |
|---|---|---|
| **探针** | readiness 用 `/actuator/health/readiness`，liveness 用 `/actuator/health/liveness` | 故意 `kill` 进程，Pod 自动重建 |
| **资源限制** | `requests/limits` 按压测数据给（driver 实测堆 ~350MB，limit 给 1Gi） | `kubectl describe pod` 能看到 limits 生效 |
| **优雅停机** | `terminationGracePeriodSeconds: 30`，Spring 的 `server.shutdown: graceful` 已配 | 滚动更新时无 5xx |
| **滚动更新** | `maxSurge: 1, maxUnavailable: 0` | 更新期间压测，成功率 100% |
| **HPA** | 按 CPU 70% 扩缩，min 1 / max 3 | 压测时 `kubectl get hpa` 看到副本数上涨 |
| **配置热更新** | ConfigMap 挂载 + `spring.cloud.kubernetes.reload` | 改配置不重启生效（可选） |

**探针参数必须实测**：`initialDelaySeconds` 设小了，JVM 还没起来就被判死，Pod 会无限重启。建议先跑一次记下启动耗时（IDEA 控制台第一行到 `Started XxxApplication` 的时间），再设 `initialDelaySeconds = 启动耗时 / 2`，配合 `failureThreshold` 兜底。

预估：3~4 小时。

---

### 阶段 F：可观测性（可选，接 02 文档）

- Prometheus 抓 `/actuator/prometheus`（需要在 4 个服务的 pom 加 `micrometer-registry-prometheus`）
- Grafana 建 4 块面板：JVM、Tomcat、Hikari、Kafka lag
- 这一步能复用之前压测时采的 7 个指标，直接对上

预估：3 小时。

---

## 4. 总览与建议顺序

| 阶段 | 内容 | 预估 | 必要性 |
|---|---|---|---|
| A | 配置外部化 + 6 个 Dockerfile | 3~4h | **必须** |
| B | docker compose 编排 + 网络原理 | 2~3h | **必须，不可压缩** |
| C | 镜像瘦身 | 1h | 砍掉（见 §10） |
| D | K8s 最小可运行 | 3~4h | **必须** |
| E | 探针/资源/HPA/滚动更新 | 3~4h | **必须**（这才是云原生） |
| F | Prometheus + Grafana | 2~3h | **必须**（K8s 没有指标等于盲飞） |

**总计 13~18 小时**，按每天 2~3 小时算是 6~7 天。

### 关于阶段 B 的工时（重要）

本文档早期版本曾打算把 B 压到 1 小时，理由是「Spring AI 那个项目已经用过 docker compose」。

**这个判断作废。** 那个项目里的 compose 是照着教程搭起来的，网络、DNS、启动顺序这些机制当时并没有真正理解，不能算「已掌握」。

所以 B 按完整工作量走，并且必须配合 §9 的原理检验：**跑通不算过，能讲清楚为什么才算过**。


---

## 5. 关键技术决策

### 5.1 为什么先 compose 再 K8s

compose 出问题时，错误信息直接指向容器（`docker logs xxx`）。K8s 出问题时，要先区分是镜像、配置、调度、网络还是探针。

有 compose 这个中间站，K8s 阶段只需要处理"编排层"的问题。

### 5.2 Eureka 在 K8s 里保留

标准云原生做法是去掉注册中心，用 K8s Service 直接寻址。但本项目 6 个模块都依赖 Eureka 做服务发现，去掉要改 Feign 客户端、Gateway 的 `lb://` 协议，属于重构而不是改造。

**保留**：registry 在 K8s 里跑一个 Pod，其他服务通过 `http://cityflow-registry:8761/eureka/` 注册。

代价是多了个单点。但这在演示环境可接受，且能讲清楚"'注册中心和 K8s Service 各自解决什么问题'——前者解决实例发现，后者解决流量路由"。

### 5.3 JDK 23 的基础镜像风险

JDK 23 不是 LTS，官方镜像的变体比 21 少。**阶段 A 第一件事就是验证**：

```powershell
docker pull eclipse-temurin:23-jre
```

拉不到的话有三个退路：

1. 用 `eclipse-temurin:23-jdk`（大 200MB，但一定有）
2. 降到 JDK 21 重新编译（Spring Boot 3.5 支持，但 `pom.xml` 的 `java.version` 和 `release` 都要改，属于项目级决策）
3. 自己写 Dockerfile，基于 `eclipse-temurin:23-jdk` 删掉编译工具

**不要等到阶段 D 才发现镜像不存在**，那时已经写了一堆 YAML。

### 5.4 命名规范（沿用 03 文档）

- 镜像：`cityflow/<服务短名>`，tag 用 git short sha
- 资源名：`cityflow-<服务名>`
- Namespace：`cityflow`

---

## 6. 风险与回退

| 风险 | 触发条件 | 应对 |
|---|---|---|
| C 盘写满 | 拉 K8s 节点镜像 | 提前迁 Docker 磁盘到 D 盘；写满后 `docker system prune -a` |
| Docker Desktop K8s 启不来 | WSL/Hyper-V 限制 | 改用 kind：`kind create cluster --name cityflow` |
| `eclipse-temurin:23-jre` 不存在 | 拉取失败 | 见 §5.3 三条退路 |
| Kafka 容器内连不上 | advertise 地址是 localhost | 加 `KAFKA_ADVERTISED_LISTENERS` 内部 listener |
| 服务启动顺序问题 | registry 没好其他就起 | compose 用 `depends_on: condition: service_healthy`；K8s 靠探针和重启重试 |
| JVM 在容器里 OOM Kill | `MaxRAMPercentage` 配了但 limit 太小 | limit 至少 1Gi；用 `kubectl describe pod` 看 `OOMKilled` |

---

## 7. 第一步做什么（明天/下次开工直接执行）

按顺序，前三条是"探路"，不做完不要写任何代码：

1. **确认 Docker 后端和 K8s 可用性**
   ```powershell
   docker version
   docker info | Select-String "Operating System|Storage Driver|Total Memory"
   kubectl version --client
   ```
2. **确认基础镜像**
   ```powershell
   docker pull eclipse-temurin:23-jre
   ```
3. **把 Docker 磁盘迁到 D 盘**（Settings → Resources → Advanced）
4. 三条都过 → 开始阶段 A1（配置外部化）

---

## 8. 与 03 文档的关系

| 03 已经定的 | 本文是否重复 |
|---|---|
| 镜像命名、tag 规则 | 不重复，直接引用 |
| JVM 档位参数 | 不重复，直接引用 |
| 非 root、tzdata、stdout | 不重复，直接引用 |
| 01~05 阶段路径 | 本文细化为 A~F，带验收命令 |

03 说"阶段 6 才写 YAML"，本文的 D、E 就是阶段 6 的落地。两者不冲突。

---

## 9. 原理检验：每个阶段结束必须能回答的问题

**跑通不算过，能讲清楚为什么才算过。** 这一节是每个阶段的真正验收标准。

之所以单独列出来，是因为「照着教程搭起来」和「理解机制」在演示时看不出区别，但在面试追问三句之后立刻露馅。本项目按「第一次接触容器和 K8s」来做，不假设任何前置经验。

### 阶段 A 之后

| 问题 | 答不上来说明 |
|---|---|
| 容器里的 `localhost` 指谁？为什么改成 `${MYSQL_HOST:localhost}` 后，本地 IDEA 和容器两种跑法都能用？ | 没理解网络命名空间隔离 |
| `EXPOSE 8080` 和 `docker run -p 8080:8080` 是一回事吗？ | 没分清「声明」和「映射」 |
| 为什么 Dockerfile 里要 `USER 1000`？默认是 root 有什么问题？ | 没理解容器逃逸风险 |
| 镜像里为什么用 JRE 不用 JDK？差的那 200MB 是什么？ | 没理解分层和运行层最小化 |

### 阶段 B 之后

| 问题 | 答不上来说明 |
|---|---|
| 同一个 compose 网络里，`cityflow-trip` 怎么找到 `cityflow-driver`？靠 IP 还是名字？ | 没理解 Docker 内嵌 DNS |
| `depends_on` 为什么不够？`condition: service_healthy` 多解决了什么？ | 把「进程启动」当成了「服务就绪」 |
| 容器怎么访问宿主机的 MySQL？`host.docker.internal` 在 Linux 上为什么不能用？ | 没理解 bridge 网络的边界 |
| 容器删了重建，IP 会变吗？那为什么配置里能写服务名、不能写 IP？ | 没理解「不可变基础设施」的动机 |
| Kafka 容器里连 `localhost:9092` 为什么连不上，要改 `KAFKA_ADVERTISED_LISTENERS`？ | 没理解 broker 会「告诉客户端该连哪」 |

### 阶段 D 之后

| 问题 | 答不上来说明 |
|---|---|
| compose 里的一个 `service`，在 K8s 里对应几个对象？分别负责什么？ | 没理解「部署」和「访问」是两件事 |
| 为什么 K8s 里不能写死 Pod IP？Service 靠什么把流量引到 Pod？ | 没理解 label selector 和 Endpoints |
| ClusterIP / NodePort / Ingress 分别工作在哪一层？各自适合什么场景？ | 只会抄 YAML |
| Pod 重启后 IP 变了，为什么调用方不受影响？ | 同上 |
| Namespace 是隔离什么？不是隔离什么？ | 误以为 Namespace 是网络隔离 |

### 阶段 E 之后

| 问题 | 答不上来说明 |
|---|---|
| liveness 和 readiness 的区别？配反了会发生什么？ | 会把「启动慢」判成「已死」，导致无限重启 |
| `startupProbe` 解决什么问题，为什么有了它就不用把 `initialDelaySeconds` 设很大？ | 没理解探针三者分工 |
| `requests` 和 `limits` 分别影响什么？给 driver 设 1Gi limit，JVM 的堆会是多少？ | 没理解调度与限制不是一回事 |
| HPA 的副本数是怎么算出来的？为什么按 CPU 扩缩在 IO 密集型服务上会失效？ | 只会调参数 |
| 滚动更新时 `maxUnavailable: 0` 保证了什么？代价是什么？ | 没理解可用性与发布速度的权衡 |
| 优雅停机为什么需要 `terminationGracePeriodSeconds` 和 `server.shutdown: graceful` 同时配？ | 会出现「请求被硬切断」 |

### 阶段 F 之后

| 问题 | 答不上来说明 |
|---|---|
| Prometheus 是 pull 还是 push？为什么 K8s 里的 Pod 要打 `prometheus.io/scrape` 标注？ | 没理解服务发现的两种模型 |
| 之前压测采的 7 个指标，怎么变成 HPA 的阈值和告警规则？ | 数据和决策链断了 |
| lag 这个指标在 Grafana 上怎么画？它反映的是消费能力还是生产能力？ | 没读懂 Kafka 的指标体系 |

---

## 10. 与其他项目的分工（JD 对齐结论）

本项目不承担全部的 JD 覆盖，只补「分布式 + 云原生」这一块。其余由另外两个项目承担，避免重复投入。

| JD 条目 | cityflow | 医院会诊 Agent | Spring AI 平台 |
|---|---|---|---|
| Java / Spring | ● | ○ | ● |
| MySQL / SQL | ● | ○ | ● |
| NoSQL / KV 存储原理 | ● Redis 四种用法 | ● Milvus | ● Redis + Milvus |
| 分布式 / 负载均衡 / 容灾 | ● | ○ | ○ |
| AI 后端集成 | ○ | ● LangGraph + RAG | ● Spring AI + MCP |
| TCP / 进程间通讯 | ○ | ○ | ● Netty + WebSocket + MCP |
| Python / 脚本 | ○ | ● | ○ |
| **云原生** | **本项目补** | ○ | 不充分 |
| 可观测性 / 线上定位 | **本项目补** | ○ | ○ |

据此砍掉两个原定阶段：

| 砍掉的 | 理由 |
|---|---|
| ~~阶段 C 镜像瘦身~~ | 1 小时换来「镜像小 200MB」，面试讲不出深度，性价比低 |
| ~~阶段 G 智能运维接口~~ | AI 能力已由另外两个项目覆盖，在本项目里再做是重复劳动 |

**结论：cityflow 只做 A / B / D / E / F 五个阶段，把云原生和可观测性讲透。**

