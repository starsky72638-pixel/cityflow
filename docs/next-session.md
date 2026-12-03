# 下次开工清单

> 记录时间：2026-12-01 00:46
> 上次停在：网关限流代码写完，**未编译、未运行**

---

## 一、已有结论（明天不用重跑，直接引用）

| 指标 | 数值 | 口径 |
|---|---|---|
| 位置异步 · 真实落库 | **4,821 行/秒** | 表行数差 ÷ 10.02s |
| 对比改造前 | **10.5 倍** | 458 行/秒 → 4,821 行/秒，同口径 |
| 三方对账 | 79,676 = 79,676 = 79,676 | 客户端 = 入队 = 位点推进，零丢失 |
| 批量写管道吞吐 | 6,840 条/秒 | 含被 INSERT IGNORE 跳过的行 |
| HTTP 入口 QPS（driver） | 7,950 | P99 452ms |

### 不要引用的两个数

`docs/loadtest-http-result.txt` 里这两行自相矛盾，算法有问题（积压峰值出现在压测中途，不是结束时刻）：

- `消费速率（排空段）9,239 条/秒` —— 混入了压测后半段的正常消费，虚高
- `积压增速 1,441 条/秒` —— `1,441 × 4.9 = 7,061`，与实际峰值 14,762 对不上

已决定不修（选 A），主结论用「4,821 行/秒 / 10.5 倍」。

---

## 二、明天第一件事：验证网关限流

代码已写完，一次都没编译过。先编译，再按顺序验证。

### 改动清单（都已落盘）

**新建**
| 文件 | 作用 |
|---|---|
| `cityflow-gateway/src/main/java/com/cityflow/gateway/ratelimit/RateLimitProperties.java` | 绑定 `cityflow.ratelimit.*` |
| `cityflow-gateway/src/main/java/com/cityflow/gateway/ratelimit/TokenBucketScript.java` | Lua 令牌桶 |
| `cityflow-gateway/src/main/java/com/cityflow/gateway/ratelimit/RateLimitFilter.java` | GlobalFilter，order = -100 |
| `cityflow-gateway/src/main/java/com/cityflow/gateway/error/GatewayErrorHandler.java` | `@Order(-2)` 统一错误响应 |

**修改**
| 文件 | 改动 |
|---|---|
| `cityflow-gateway/pom.xml` | 加 `spring-boot-starter-data-redis-reactive` |
| `cityflow-gateway/src/main/resources/application.yml` | 加 `spring.data.redis` + `cityflow.ratelimit` |

### 验证步骤

**1. 编译**

IDEA 里 `Ctrl+F9`。报错就贴错误行，重点看两类：
- `ReactiveStringRedisTemplate` 找不到 → 依赖没下下来，`mvn -pl cityflow-gateway -am clean install`
- `RedisScript` 泛型不匹配 → `RedisScript.of(LUA, Long.class)` 这行

**2. 启动**

顺序不能乱：`registry(8761)` → `driver(8082)` → `gateway(8080)`。

gateway 控制台出现 `Netty started on port 8080` 即成功。

**3. 验证正常放行**

```powershell
curl.exe -i http://localhost:8080/api/drivers/2001
```

期望 `HTTP/1.1 200`。

**4. 验证 429 + JSON**

先临时把 `application.yml` 改成小阈值：

```yaml
    replenish-rate: 5
    burst-capacity: 10
```

重启 gateway，然后连打 20 次：

```powershell
1..20 | ForEach-Object {
  try {
    $r = Invoke-WebRequest -Uri "http://localhost:8080/api/drivers/2001" -UseBasicParsing -TimeoutSec 3
    "$_  $($r.StatusCode)"
  } catch {
    "$_  $($_.Exception.Response.StatusCode.value__)"
  }
}
```

期望：前 10 个 `200`，第 11 个开始全是 `429`，body 形如：

```json
{"code":"RATE_LIMITED","message":"请求过于频繁，请稍后重试","retryAfter":1,"path":"/api/drivers/2001","timestamp":1764...}
```

**5. 改回真实阈值**

```yaml
    replenish-rate: 1500
    burst-capacity: 3000
```

**6. 验证 503 统一格式**

IDEA 里停掉 driver 服务，然后：

```powershell
curl.exe -i http://localhost:8080/api/drivers/2001
```

期望 `503` + `{"code":"SERVICE_UNAVAILABLE","message":"下游服务暂不可用，请稍后重试",...}`。
如果出来的是 Netty 堆栈或 `{"timestamp":...,"status":500,"error":"Internal Server Error"}`，说明 `GatewayErrorHandler` 没生效（order 没压过默认的 -1）。

---

## 三、限流跑通之后（可选，别拖太久）

真正的限流压测：用阈值 1500 跑一次，看网关在超过 1500 时是否稳定返回 429，而不是打穿到 driver。

最省事的做法是给 `HttpLoadTest` 加一个 `gateway` 场景（`TARGET_URL` 指向 `http://localhost:8080/api/drivers/2001/location/async`），复用现有的闭环压测和资源采样。

---

## 四、还没做的（按优先级）

1. **容器化**：6 个模块一个 Dockerfile 都没有。注意 MySQL 现在是本机 `mysqld`，不是容器，compose 化要先决定 MySQL 迁不迁
2. **排队号 queueToken**：`docs/01` 3.3 提到的「限流 → 排队 → 轮询」，需要前端配合，独立一轮
3. **Prometheus + Grafana**：`docs/02` 里的阶段 6，把 actuator 指标接进大盘
4. **README**：把 5 个阶段的架构和实测数据整理成项目入口文档

---

## 五、环境备忘

| 组件 | 形态 | 备注 |
|---|---|---|
| MySQL 8 | **本机 mysqld 服务** | 不是容器，没有 mysql CLI（不在 PATH），用 IDEA Database 面板 |
| Redis 7.4 | 容器 `cf-redis` | 端口 6379 |
| Kafka 3.9 | 容器 `cf-kafka` | KRaft 单节点，topic `driver-location` 3 分区 |
| 数据库 | 7 个 | `cf_trip` / `cf_driver` / `cf_pricing` / `cf_user` / `cf_dispatch` / `cf_payment` / `cf_risk` |
| 司机数据 | `cf_driver.driver` 有 10 条 | id 2001~2010 |

压测工具 `HttpLoadTest` 当前状态：`SCENARIO="loc-async"`，`CONCURRENCY=500`，`DURATION_SECONDS=10`，
司机轮换 2001~2010（`DRIVER_ID_MIN/MAX`）。
