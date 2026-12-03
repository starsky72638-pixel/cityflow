# CityFlow 部署与 K8s 规划

> 文档编号：03
> 启用阶段：**阶段 1 定规范**（镜像命名、JVM 档位）、**阶段 6 落清单**（K8s 编排、CI）
> 前置文档：00-infra-setup-plan.md、02-observability.md
> **本文只定规范，不写 YAML 清单** —— 理由见 §0.2

---

## 0. 边界说明

### 0.1 三阶段演进路径

| 阶段 | 交付方式 | 为什么这样 |
|---|---|---|
| 1–3 | `docker-compose` 起中间件，服务用 IDEA 直接跑 | 改代码即时生效，调试最快 |
| 4–5 | 服务打成 jar，单机 `java -jar` + systemd 托管 | 练 Linux 运维、JVM 调参、日志切割 |
| 6 | 镜像化 + K8s 编排 | 有前面两个阶段的基础，才知道 K8s 到底替你做了什么 |

跳步的代价：直接在 K8s 里开发，出问题时你分不清是代码错、配置错还是编排错，三层同时黑箱。

### 0.2 为什么现在不写 K8s 清单

三个参数现在都定不了：

| 参数 | 依赖什么才能定 |
|---|---|
| 探针 `path` / `initialDelaySeconds` | Actuator 端点是否就绪、JVM 启动耗时（要实测） |
| `resources.requests/limits` | 压测得出的真实内存与 CPU 占用 |
| 镜像 `tag` 与仓库地址 | CI 规则、镜像仓库是否已建 |

现在硬写出来的 YAML，阶段 6 必然全部重写。但下面这些**规范**必须现在定，因为定错了 11 个服务都要返工：镜像命名、tag 规则、资源档位、命名空间、配置注入方式、优雅停机时长。

---

## 1. 镜像规范

### 1.1 命名与 tag

| 项 | 规则 | 示例 |
|---|---|---|
| 镜像名 | `cityflow/<服务短名>` | `cityflow/trip` |
| tag | `<git short sha>` 或 `<语义版本>` | `a1b2c3d`、`v0.1.0` |
| **禁止** | `latest`、`dev`、`test` 这类可变 tag | —— |

禁止可变 tag 的原因：出问题时无法确定线上跑的是哪次提交。sha 是唯一能反向定位代码的标识。

### 1.2 两种构建方式

**方案 A（推荐，本项目采用）：jar 预构建，镜像只做运行层**

```
1. 本机或 CI 执行 mvn clean package
2. Dockerfile 直接 COPY target/*.jar
```

优点：构建快、缓存命中率高、不用解决「Maven 基础镜像 + JDK 23」的版本匹配问题。

**方案 B：多阶段构建（一次构建出镜像）**

```
阶段1：Maven + JDK 23 → mvn package
阶段2：JRE 23 → COPY --from=build
```

优点：环境自包含，CI 更干净。代价：需要确认 Maven 官方镜像有 JDK 23 变体，没有则要自己在 `eclipse-temurin:23-jdk` 里装 Maven。

阶段 6 再决定用哪个，现在只需要知道**两种都得有 `.dockerignore`**。

### 1.3 `.dockerignore`（必须有）

必须排除：`target/`、`.git/`、`.idea/`、`docs/`、`*.md`、`*.iml`。

不排除的后果：构建上下文从几 MB 涨到几百 MB，每次构建都上传一遍，慢十倍。

### 1.4 运行层五个硬要求

| 要求 | 原因 |
|---|---|
| 用 **JRE** 不用 JDK | 镜像小 200MB+，且不给人留编译入口 |
| 非 root 用户运行（`USER 1000`） | 容器逃逸时的最低防线 |
| `ENV TZ=Asia/Shanghai` + 装 tzdata | 不装 tzdata，时区设置无效，日志差 8 小时 |
| 只暴露一个端口 | 一个容器一个进程一个端口 |
| 日志输出到 **stdout** | 见 02 文档 §4.2 |

---

## 2. JVM 档位

容器里**不要写死 `-Xmx`**，用 `MaxRAMPercentage` 让 JVM 跟着容器的 limit 走：

| 档位 | 适用服务 | 堆占比 | 大致堆大小（limit 1Gi 时） |
|---|---|---|---|
| small | gateway、registry、pricing | 60% | ~600MB |
| medium | user、driver、trip、dispatch | 60% | ~600MB |
| large | location、notify（长连接） | 70% | ~700MB |

统一参数：

```
-XX:MaxRAMPercentage=60
-XX:+UseG1GC
-XX:+HeapDumpOnOutOfMemoryError
-XX:HeapDumpPath=/tmp
-Xlog:gc*:stdout:time
```

`MaxRAMPercentage` 必须配合容器的 `limits.memory` 才有意义；如果 limit 设得过大（比如 4Gi），JVM 会按 4Gi 算堆，瞬间把节点吃满。**档位和 limit 必须成对定义**，见 §4.2。

---

## 3. Linux 单机阶段要练的东西（阶段 4–5）

这一阶段不是「过渡」，是 K8s 的前置知识。K8s 里的很多行为（探针、优雅停机、资源限制）本质就是这些东西的抽象。

| 项 | 要做什么 | 判据 |
|---|---|---|
| 进程托管 | systemd unit 文件，`Restart=always` | `kill -9` 后 3 秒内自动拉起 |
| 文件句柄 | `ulimit -n 65535` | 压测时不出现 `Too many open files` |
| 端口与连接 | `ss -s`、`ss -lntp` | 能看出 TIME_WAIT 堆积 |
| CPU/IO | `top -Hp`、`iostat -x 1` | 能定位是 CPU 密集还是 IO 等待 |
| 日志切割 | logrotate 或 logback 自带滚动 | 磁盘不被日志吃满 |
| JVM 诊断 | `jstat -gcutil <pid> 1000`、`jstack` | GC 频率、线程死锁能自己看 |

---

## 4. K8s 规范（阶段 6 落清单，现在定规则）

### 4.1 命名空间与环境

| 命名空间 | 用途 |
|---|---|
| `cityflow-dev` | 本地 K8s 开发 |
| `cityflow-test` | 联调 |
| `cityflow-prod` | 生产（本项目不落地，只留规范） |

对象命名统一 `<服务名>-<类型>`，如 `trip-deployment`、`trip-svc`、`trip-hpa`。不要用 `deploy-1`、`test` 这种名字。

### 4.2 资源档位（三档，不许各服务自定义）

| 档位 | requests.cpu | requests.memory | limits.cpu | limits.memory | 适用 |
|---|---|---|---|---|---|
| `small` | 200m | 512Mi | 500m | 768Mi | gateway、registry |
| `medium` | 500m | 768Mi | 1000m | 1Gi | user、driver、pricing、risk |
| `large` | 1000m | 1Gi | 2000m | 1.5Gi | trip、dispatch、location、notify |

规则：

- **`limits` 必须设**，否则一个服务内存泄漏会拖垮整个节点
- `requests.memory` 与 `limits.memory` 的比值保持在 0.75 左右，避免节点超卖过度
- CPU `limits` 不要低于 `requests` 的 2 倍，否则突发流量直接被限流（CPU 限流是 K8s 上最隐蔽的延迟来源）

### 4.3 探针（三种都要配）

| 探针 | 路径 | 参数 | 作用 |
|---|---|---|---|
| `startupProbe` | `/actuator/health/liveness` | `failureThreshold=30, periodSeconds=2` | JVM 启动慢，给 60 秒启动窗口。**没有它，liveness 会把正在启动的服务反复杀掉** |
| `livenessProbe` | `/actuator/health/liveness` | `periodSeconds=10, failureThreshold=3` | 进程卡死才重启 |
| `readinessProbe` | `/actuator/health/readiness` | `periodSeconds=5, failureThreshold=2` | 依赖没就绪就不接流量 |

**硬规则（02 文档已强调，这里再写一次）**：`liveness` 绝不能包含数据库检查，否则 DB 抖动会导致所有副本同时重启。

### 4.4 配置注入

| 类型 | 用什么 | 内容 |
|---|---|---|
| 普通配置 | ConfigMap + `envFrom` | 服务地址、日志级别、限流阈值 |
| 敏感配置 | Secret + `envFrom` | 数据库密码、JWT 密钥 |
| 启动参数 | `JAVA_TOOL_OPTIONS` 环境变量 | JVM 参数、SkyWalking agent |

不要用 ConfigMap 挂载 `application.yml` 覆盖——Spring Boot 的 profile 机制已经够用，两套配置来源会打架。**环境变量覆盖是唯一入口。**

### 4.5 服务暴露

| 服务 | 类型 | 说明 |
|---|---|---|
| gateway | `LoadBalancer` 或 `Ingress` | 唯一对外入口 |
| 其他业务服务 | `ClusterIP` | 只允许集群内访问，**不要图省事全用 NodePort** |
| registry | `ClusterIP` | 内部注册 |

Ingress 用 nginx-ingress，路径复用 01 文档的路由规则（`/api/trip/**` → `cityflow-trip`）。

### 4.6 扩缩容

| 项 | 配置 |
|---|---|
| HPA 类型 | `autoscaling/v2` |
| 指标 | CPU 平均利用率 60%，阶段 6 后期接 QPS（需 Prometheus Adapter） |
| 副本范围 | `minReplicas=2, maxReplicas=6` |
| 扩容冷却 | 默认 3 分钟，够用；缩容冷却建议调到 5 分钟，防抖动 |

`minReplicas=2` 的理由：单副本时滚动发布必然有一段时间不可用。

HPA 与 JVM 启动慢的冲突：扩容出来的新 Pod 要 20–30 秒才就绪，这段时间流量还是打在老 Pod 上。所以 **HPA 只解决「持续高负载」，不解决「秒级尖峰」**——秒级尖峰靠 01 文档的网关限流 + 排队挡。

### 4.7 优雅停机（最容易漏，漏了必丢请求）

| 项 | 取值 |
|---|---|
| `terminationGracePeriodSeconds` | 30（长连接服务 60） |
| `preStop` | `sleep 5` |
| Spring 配置 | `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=25s` |

原理：Pod 被删时，K8s 会**同时**做两件事——发 SIGTERM、从 Endpoints 摘除。摘除是异步的，要几秒才在所有节点生效。如果不等这几秒就退出，这几秒进来的请求全部 502。

`preStop sleep 5` 就是为了等这个时间窗口，**这不是玄学，是必须的**。

### 4.8 长连接服务的特殊处理

`notify` 服务持有 WebSocket 长连接，与无状态服务的处理不同：

| 问题 | 处理 |
|---|---|
| 连接粘性 | Service 配 `sessionAffinity: ClientIP` |
| 滚动发布断连 | `terminationGracePeriodSeconds=60`，`preStop` 里主动关闭连接并让客户端重连 |
| 扩容无效 | 连接不重平衡，扩容后新 Pod 分不到连接——需要客户端重连机制，不能只靠 HPA |

### 4.9 中间件不进 K8s

MySQL / Redis / Kafka **不用 StatefulSet 部署**，本地阶段继续用 docker-compose 起在宿主机。

服务跑在 K8s 里、中间件在宿主机上时，连接地址用 `host.docker.internal`（Docker Desktop 的 K8s 支持）。

理由：StatefulSet + PV + 有状态运维是另一个大主题，本项目要练的是「应用怎么跑在 K8s 上」，不是「怎么运维数据库」。混在一起会让阶段 6 变成运维灾难。

---

## 5. 发布策略

| 策略 | 配置 | 适用 |
|---|---|---|
| 滚动发布（默认） | `maxSurge=1, maxUnavailable=0` | 所有服务 |
| 金丝雀 | 两个 Deployment（`trip-stable` / `trip-canary`）+ Ingress 按权重分流 10% | 阶段 6 演练一次 |

`maxUnavailable=0` 的含义：发布过程中可用副本数不减少。配合 `minReplicas=2`，能保证零停机。

回滚：`kubectl rollout undo deployment/trip-deployment`，前提是**镜像 tag 是不可变的**（§1.1 已定）。用 `latest` 的话，回滚回去还是最新镜像，等于没回滚。

---

## 6. CI 流水线（阶段 6）

| 步骤 | 命令 | 失败即阻断 |
|---|---|---|
| 1. 环境 | JDK 23 + Maven 缓存（`~/.m2`） | —— |
| 2. 编译 | `mvn -B -T 1C clean package` | 是 |
| 3. 测试 | `mvn test` | 是 |
| 4. 构建镜像 | `docker build -t cityflow/<svc>:<sha>` | 是 |
| 5. 推送 | `docker push` | 是 |
| 6. 部署 | `kubectl set image deployment/<svc> ...` | 是 |
| 7. 验证 | `kubectl rollout status` 超时 120s | 是 |

`-T 1C` = 每个 CPU 核一个线程并行构建，多模块项目构建时间能砍一半以上。

---

## 7. 阶段验收

| 阶段 | 验收标准 |
|---|---|
| 1 | 能 `docker build` 出网关镜像并 `docker run` 起来，`curl /actuator/health` 返回 UP |
| 4 | systemd 托管，`kill -9` 后自动拉起；`jstat` 能看到 GC 数据 |
| 6 | `kubectl get pods -n cityflow-dev` 全部 `Running` 且 `READY 1/1`；压测时 HPA 从 2 扩到 4；执行 `kubectl rollout restart` 期间用 `curl` 循环请求**零 5xx**；`kubectl rollout undo` 能在 60 秒内回到上一版本 |

---

## 8. 现在（阶段 1）就要定下来的四件事

1. 镜像命名 `cityflow/<服务短名>`、tag 用 git sha、**禁 latest**
2. `.dockerignore` 排除 `target/ .git/ .idea/ docs/`
3. JVM 参数统一 `MaxRAMPercentage=60` + G1 + heapdump
4. 日志进 stdout，不写文件

这四条一旦晚定，后面每个服务都要改 Dockerfile。

---

## 9. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-11-24 | 初版：确立镜像/tag 规范、JVM 档位、资源三档、探针规则、优雅停机、中间件不进 K8s |
