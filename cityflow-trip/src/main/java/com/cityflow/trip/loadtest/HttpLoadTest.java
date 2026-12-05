package com.cityflow.trip.loadtest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;

/**
 * HTTP 压测工具 —— 用 JDK 自带的 HttpClient + 虚拟线程，不引 JMH / Gatling 这类压测框架。
 *
 * <p>唯一的第三方依赖是 kafka-clients 的 AdminClient，用来在压测进行中同步读消费组位点
 * （见 {@link KafkaLagSampler}）。它已经在 spring-kafka 的传递依赖里，不额外引入。
 *
 * <p><b>并发模型：闭环（closed-loop）固定并发。</b>
 * 开 CONCURRENCY 个常驻虚拟线程，每个线程「发一个 → 等返回 → 再发下一个」，
 * 直到打满 TOTAL 或到达 DURATION_SECONDS 时限。
 * 只有闭环才能测出「固定并发下的稳定吞吐与延迟分布」；
 * 一次性扔出 N 个任务会让并发数随时间波动，测到的不是稳定态。
 *
 * <p><b>为什么不按 TOTAL 创建线程：</b>20 万虚拟线程虽然能建出来，
 * 但堆和 GC 会被拖下水，测出来的数字掺入了客户端自身开销。
 *
 * <p><b>为什么要同时采服务端指标：</b>只看客户端延迟无法区分
 * 「Tomcat 线程打满」还是「Hikari 连接池打满」——两者都表现为 P99 飙高，
 * 但解法完全相反。所以压测期间每 200ms 拉一次 /actuator/metrics 记峰值。
 */
public class HttpLoadTest {

    // ======================= 可调参数 =======================

    /**
     * 压测场景。**只改这一个值**，URL / 方法 / 请求体全部由它推导。
     *
     * <ul>
     *   <li>{@code trip-read}    GET  /trips/{id}                        只读详情</li>
     *   <li>{@code trip-create}  POST /trips                             下单（写库）</li>
     *   <li>{@code loc-sync}     POST /drivers/2001/location/sync        位置同步写库</li>
     *   <li>{@code loc-async}    POST /drivers/2001/location/async       位置异步削峰（直连 driver）</li>
     *   <li>{@code gateway}      POST /api/drivers/2001/location/async   走网关，验证限流是否挡得住</li>
     * </ul>
     */
    private static final String SCENARIO = "gateway";

    /**
     * 司机 ID 轮换区间（闭区间）。
     *
     * <p><b>为什么必须轮换：</b>轨迹表唯一键是 {@code (driver_id, reported_at)}，而 reported_at 精确到毫秒。
     * 固定单个司机时，1 秒最多只能落 1,000 行 —— 这不是数据库能力，是「1 秒只有 1,000 个毫秒」这个算术事实。
     *
     * <p>实测证据：固定 2001 压 10 秒，入队 79,160 条，committed 也涨了 79,160，
     * 但表里总共只有 23,415 行（含之前的测试），说明九成以上被 {@code INSERT IGNORE} 静默跳过。
     *
     * <p>轮换 10 个司机后，每秒上限变成 10,000 行，才测得出真实落库速率。
     * 区间来自 {@code SELECT id FROM cf_driver.driver}，超出的 ID 会在 ingestBatch 里被当成「司机不存在」跳过。
     */
    private static final long DRIVER_ID_MIN = 2001;
    private static final long DRIVER_ID_MAX = 2010;

    /** 目标接口（由 SCENARIO 推导）。位置类接口带 %d，按请求序号轮换司机 ID */
    private static final String TARGET_URL = switch (SCENARIO) {
        case "trip-create" -> "http://localhost:8085/trips";
        case "loc-sync" -> "http://localhost:8082/drivers/%d/location/sync";
        case "loc-async" -> "http://localhost:8082/drivers/%d/location/async";
        // 走网关：/api 前缀由 StripPrefix=1 剥掉，转发到 driver 的同一个接口。
        // 轮换司机在这里没有限流意义（限流 key 是 routeId + IP，跟司机无关），
        // 但保留轮换是为了让 Kafka 那边的分区分布和 loc-async 一致，方便横向对比。
        case "gateway" -> "http://localhost:8080/api/drivers/%d/location/async";
        default -> "http://localhost:8085/trips/2127060032019070978";
    };

    /**
     * 预先拼好的 URL 池。
     *
     * <p>不做成「每次请求 String.format」：压测热路径上每秒上万次字符串拼接 + URI 解析，
     * 客户端自身的开销会掺进延迟数据里。10 个 URL 在类加载时拼一次就够。
     */
    private static final URI[] URI_POOL = buildUriPool();

    private static URI[] buildUriPool() {
        if (!TARGET_URL.contains("%d")) {
            return new URI[]{URI.create(TARGET_URL)};
        }
        int n = (int) (DRIVER_ID_MAX - DRIVER_ID_MIN + 1);
        URI[] pool = new URI[n];
        for (int i = 0; i < n; i++) {
            pool[i] = URI.create(String.format(TARGET_URL, DRIVER_ID_MIN + i));
        }
        return pool;
    }

    /** 是否在轮换司机。非位置类场景池里只有一个 URL，走原来的固定路径 */
    private static final boolean ROTATING_DRIVER = URI_POOL.length > 1;

    /** HTTP 方法（由 SCENARIO 推导） */
    private static final String METHOD = "trip-read".equals(SCENARIO) ? "GET" : "POST";

    /** POST 请求体（由 SCENARIO 推导） */
    private static final String BODY = switch (SCENARIO) {
        case "trip-create" -> "{\"passengerId\":1002,\"cityId\":1,"
                + "\"originLng\":116.404,\"originLat\":39.915,\"originAddress\":\"Qianmen\","
                + "\"destLng\":116.434,\"destLat\":39.908,\"destAddress\":\"Jianguomen\"}";
        case "loc-sync", "loc-async", "gateway" -> "{\"lng\":116.404,\"lat\":39.915}";
        default -> "";
    };

    /**
     * 总请求数上限（与 DURATION_SECONDS 谁先到就停）。
     *
     * <p>设得很大，实际上由时长上限先触发 —— 同步版和异步版必须**跑同样长的时间**，
     * 否则「谁打得快谁跑得久」会让对比失真。
     */
    private static final int TOTAL = 500_000;

    /** 压测时长上限（秒）。0 表示只按 TOTAL 计数，不限时 */
    private static final int DURATION_SECONDS = 60;

    /**
     * 并发数 = 常驻虚拟线程数。
     *
     * <p>500 表示「稳定保持 500 个请求在飞」，不是「总共 500 个请求」。
     */
    private static final int CONCURRENCY = 500;

    /** 单个请求超时（秒）。设短一点，超时直接算失败——真实用户也不会等 30 秒 */
    private static final int TIMEOUT_SECONDS = 10;

    /** 结果输出文件（相对项目根目录） */
    private static final String RESULT_FILE = "docs/loadtest-http-result.txt";

    // ======================= 资源采样配置 =======================

    /**
     * 被压服务的 actuator 基址，**从 TARGET_URL 推导**，不能写死。
     *
     * <p>踩过的坑：之前写死成 :8085，压 driver(:8082) 的时候采到的是 trip 的空闲数据，
     * 结果 CPU 1.6%、Tomcat 忙线程 1.0 —— 明显与 1700 QPS 矛盾。采样地址必须跟着目标走。
     *
     * <p>注意不能带尾斜杠：Spring Boot 3 默认不匹配尾斜杠，会 404。
     */
    private static final String METRICS_BASE = "gateway".equals(SCENARIO)
            // 网关是 WebFlux（Netty），没有 tomcat.threads.* 和 hikaricp.* 指标，
            // 采它只会得到一排 [MISS]。这一轮真正要看的瓶颈在 driver，所以指标仍然采 8082。
            ? "http://localhost:8082/actuator/metrics"
            : deriveMetricsBase();

    private static String deriveMetricsBase() {
        // TARGET_URL 里可能有 %d 占位符，直接 URI.create 会因为 %d 不是合法转义而抛异常
        URI u = URI.create(TARGET_URL.replace("%d", "2001"));
        int port = u.getPort() > 0 ? u.getPort() : 80;
        return u.getScheme() + "://" + u.getHost() + ":" + port + "/actuator/metrics";
    }

    /** 采样间隔：200ms 一轮，35 秒约 175 个样本，足够看峰值 */
    private static final int SAMPLE_INTERVAL_MS = 200;

    // ======================= Kafka 位点采样配置 =======================

    /**
     * 是否同步观察 Kafka 消费位点。
     *
     * <p>只有 {@code loc-async}（直连异步）和 {@code gateway}（走网关的同一接口）才有这一层：
     * 另外两个场景要么根本不碰 Kafka，要么走同步落库路径，位点全程不动，采了也是满屏的 0。
     *
     * <p>gateway 场景必须开：限流的作用就是「把进入系统的量压下去」，
     * 而「入队速率」正是被压住的直接证据——客户端打 8000，Kafka 只该收到 1500 左右。
     * 关掉时不建 AdminClient、不等待，其余场景行为与改造前完全一致。
     */
    private static final boolean KAFKA_WATCH =
            "loc-async".equals(SCENARIO) || "gateway".equals(SCENARIO);

    /** 必须与 cityflow-driver 的 spring.kafka.bootstrap-servers 一致 */
    private static final String KAFKA_BOOTSTRAP = "localhost:9092";

    /** 要观察的消费组与主题 */
    private static final String KAFKA_GROUP = "cg-location-archive";
    private static final String KAFKA_TOPIC = "driver-location";

    /**
     * 位点采样间隔。
     *
     * <p>比资源采样的 200ms 粗：每抓一次要发两个 RPC（查组位点 + 查分区末尾），
     * 500ms 已经足够画出积压曲线，再密只是给 broker 添无谓的负担。
     */
    private static final int KAFKA_SAMPLE_INTERVAL_MS = 500;

    /**
     * 压测结束后最多再等多久「把积压消费到 0」。
     *
     * <p>为什么必须等这一段：压测进行期间入队速度远大于消费速度，lag 一路涨，
     * 这时的 committed 斜率被「有多少条可拉」限制，不是消费者的真实能力。
     * 压测一停就不再产生新消息，lag 单调下降，这一段的斜率才是处理能力上限。
     */
    private static final int DRAIN_TIMEOUT_SECONDS = 180;

    /** 改造前逐条消费的实测基线，仅用于报告里算「提升多少倍」 */
    private static final double BASELINE_RATE_BEFORE = 458;


    /**
     * 要采的指标。
     *
     * @param name    actuator 里的指标名
     * @param label   报告里显示的中文名
     * @param divisor 显示时除多少（CPU 传 0.01 把 0.45 变成 45%；内存传 1048576 变成 MB）
     * @param unit    单位后缀
     */
    private record MetricDef(String name, String label, double divisor, String unit) {
    }

    private static final List<MetricDef> METRICS = List.of(
            // 注意：不是 jvm.cpu.usage —— Micrometer 的 jvm.* 组里没有 cpu，进程 CPU 叫 process.cpu.usage
            new MetricDef("process.cpu.usage", "进程 CPU 使用率", 0.01, "%"),
            new MetricDef("jvm.memory.used", "JVM 内存占用", 1024 * 1024, "MB"),
            // tomcat.* 需要 server.tomcat.mbeanregistry.enabled=true，Boot 3.4 起默认关闭
            new MetricDef("tomcat.threads.busy", "Tomcat 忙线程", 1, ""),
            new MetricDef("tomcat.threads.config.max", "Tomcat 最大线程", 1, ""),
            new MetricDef("hikaricp.connections.active", "Hikari 活跃连接", 1, ""),
            new MetricDef("hikaricp.connections.pending", "Hikari 等待连接", 1, ""),
            new MetricDef("jvm.threads.live", "JVM 线程数", 1, "")
    );

    // ======================= 主流程 =======================

    public static void main(String[] args) throws Exception {

        System.out.println("==============================================");
        System.out.println(" HTTP 压测（闭环，固定并发）");
        System.out.println("==============================================");
        System.out.println("目标:     " + (ROTATING_DRIVER
                ? URI_POOL[0] + "  ~  " + URI_POOL[URI_POOL.length - 1]
                + "   （轮换 " + URI_POOL.length + " 个司机）"
                : TARGET_URL));
        System.out.println("方法:     " + METHOD);
        System.out.println("并发:     " + CONCURRENCY + " 个常驻虚拟线程");
        System.out.println("请求上限: " + TOTAL);
        System.out.println("时长上限: " + (DURATION_SECONDS > 0 ? DURATION_SECONDS + "s" : "不限"));
        System.out.println("超时:     " + TIMEOUT_SECONDS + "s");
        System.out.println("采样:     " + METRICS_BASE + "  每 " + SAMPLE_INTERVAL_MS + "ms");
        System.out.println();

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        AtomicInteger success = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger clientError = new AtomicInteger();   // 4xx
        AtomicInteger serverError = new AtomicInteger();   // 5xx
        // 429 虽然也算 4xx，但它和「参数错」完全是两回事：一个是限流主动挡的，
        // 一个是请求本身有问题。混在一起就看不出限流到底挡了多少，所以单独计数。
        AtomicInteger rateLimited = new AtomicInteger();

        // 已领取的请求序号，保证「全局最多发 TOTAL 个」
        AtomicInteger issued = new AtomicInteger();

        List<Long> latenciesMs = Collections.synchronizedList(
                new ArrayList<>(Math.min(TOTAL, 250_000)));

        // 并发闸门：所有线程同时开始，避免「先启动的先跑」造成的时间偏差
        CountDownLatch startGate = new CountDownLatch(1);
        // 截止时刻（nanoTime），开闸前写入
        AtomicLong deadline = new AtomicLong(0);
        long durationNanos = DURATION_SECONDS > 0 ? DURATION_SECONDS * 1_000_000_000L : 0;

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        List<Future<?>> futures = new ArrayList<>(CONCURRENCY);

        for (int w = 0; w < CONCURRENCY; w++) {
            futures.add(pool.submit(() -> {
                startGate.await();
                while (true) {
                    int seq = issued.getAndIncrement();
                    if (seq >= TOTAL) {
                        break;
                    }
                    if (durationNanos > 0 && System.nanoTime() > deadline.get()) {
                        break;
                    }

                    // 按请求序号轮换司机：10 个司机分摊后每毫秒每司机不足 1 条，
                    // (driver_id, reported_at) 基本不冲突，落库量才反映数据库真实写入能力。
                    // 不轮换时池里只有一个元素，seq % 1 恒为 0，行为与原来完全一致。
                    HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI_POOL[seq % URI_POOL.length])
                            .timeout(Duration.ofSeconds(TIMEOUT_SECONDS));

                    if ("POST".equalsIgnoreCase(METHOD)) {
                        reqBuilder.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(BODY, StandardCharsets.UTF_8));
                    } else {
                        reqBuilder.GET();
                    }

                    long t0 = System.nanoTime();
                    try {
                        HttpResponse<String> resp = client.send(reqBuilder.build(),
                                HttpResponse.BodyHandlers.ofString());
                        latenciesMs.add((System.nanoTime() - t0) / 1_000_000);

                        int code = resp.statusCode();
                        if (code >= 200 && code < 300) {
                            success.incrementAndGet();
                        } else if (code >= 500) {
                            serverError.incrementAndGet();
                            failed.incrementAndGet();
                        } else {
                            if (code == 429) {
                                rateLimited.incrementAndGet();
                            }
                            clientError.incrementAndGet();
                            failed.incrementAndGet();
                        }
                    } catch (Exception e) {
                        latenciesMs.add((System.nanoTime() - t0) / 1_000_000);
                        failed.incrementAndGet();
                        if (seq < 5) {
                            System.out.println("[异常样本] " + e.getClass().getSimpleName() + ": " + e.getMessage());
                        }
                    }
                }
                return null;
            }));
        }

        // 探测 actuator 上有哪些指标真存在，避免整场压测都在采一个不存在的名字
        Set<String> available = probeMetrics();

        // 资源采样必须在开闸前启动，开闸后立刻开始记录
        ResourceSampler sampler = new ResourceSampler(available);
        sampler.start();

        // Kafka 位点采样同样在开闸前启动，并且先同步抓一次基线。
        // 速率 = 位点增量 / 时间增量；没有 t0 的基线，开头那一段增量就落不到任何区间里。
        KafkaLagSampler lagSampler = null;
        if (KAFKA_WATCH) {
            System.out.println("位点采样: " + KAFKA_GROUP + " @ " + KAFKA_BOOTSTRAP
                    + "  每 " + KAFKA_SAMPLE_INTERVAL_MS + "ms");
            lagSampler = new KafkaLagSampler();
            lagSampler.sampleNow();
            lagSampler.start();
        }

        // 开闸
        long wallStartMillis = System.currentTimeMillis();
        long wallStart = System.nanoTime();
        deadline.set(wallStart + durationNanos);
        startGate.countDown();

        for (Future<?> f : futures) {
            f.get();
        }

        long wallMs = (System.nanoTime() - wallStart) / 1_000_000;
        long wallEndMillis = System.currentTimeMillis();

        sampler.close();
        pool.shutdown();

        // 压测一停就不再产生新消息，此时 lag 单调下降，这一段的斜率才是消费者的真实能力。
        // 不等这一段，报告里只有「涨了多少」，没有「消化多快」。
        boolean drained = false;
        if (lagSampler != null) {
            System.out.println("压测结束，继续盯着位点直到积压消化完（最多等 "
                    + DRAIN_TIMEOUT_SECONDS + " 秒）...");
            drained = lagSampler.awaitDrained();
            System.out.println(drained
                    ? "  积压已清零，消费速率取排空段斜率"
                    : "  等满 " + DRAIN_TIMEOUT_SECONDS + " 秒仍未清零，说明消费速度顶不上入队速度");
            lagSampler.close();
        }

        String report = buildReport(wallMs, success.get(), failed.get(),
                clientError.get(), serverError.get(), rateLimited.get(), latenciesMs)
                + buildResourceSection(sampler)
                + (lagSampler == null ? ""
                        : buildKafkaSection(lagSampler, wallStartMillis, wallEndMillis, drained));

        System.out.println(report);

        Path out = Path.of(RESULT_FILE);
        Files.createDirectories(out.getParent());
        Files.writeString(out, report, StandardCharsets.UTF_8);

        System.out.println("结果已写入: " + out.toAbsolutePath());
    }

    // ======================= 服务端资源采样 =======================

    /**
     * 压测前先问一次 actuator「你有哪些指标」，避免整场压测都在采一个不存在的名字。
     *
     * <p>踩过的坑：Micrometer 的 jvm.* 组里没有 cpu，进程 CPU 叫 process.cpu.usage；
     * 另外 `/actuator/metrics/`（带尾斜杠）会 404，Spring Boot 3 默认不匹配尾斜杠。
     * 两者都只会得到 404，不会报错，很难察觉。
     *
     * @return 可用指标名集合；探测本身失败时返回 null，表示不知情，按全部指标尽力采样
     */
    private static Set<String> probeMetrics() {
        System.out.println("可用指标检查（" + METRICS_BASE + "）:");
        try {
            HttpClient probeClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(METRICS_BASE))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> resp = probeClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                System.out.println("  ! 返回 HTTP " + resp.statusCode() + "，将尝试全部指标");
                return null;
            }
            Set<String> available = new LinkedHashSet<>();
            String body = resp.body();
            for (MetricDef d : METRICS) {
                if (body.contains("\"" + d.name() + "\"")) {
                    available.add(d.name());
                    System.out.println("  [OK]   " + d.name() + "  (" + d.label() + ")");
                } else {
                    System.out.println("  [MISS] " + d.name() + "  未提供，跳过");
                }
            }
            return available;
        } catch (Exception e) {
            System.out.println("  ! 探测失败: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * 压测期间轮询 actuator，记录每个指标的均值与峰值。
     *
     * <p>采样请求每 200ms 一次、单次 2 秒超时，对被测服务影响可忽略。
     *
     * <p>拉取失败不会让压测失败，但失败原因逐指标记录下来写进报告——
     * 静默丢弃数据比直接报错更危险。
     */
    private static final class ResourceSampler implements AutoCloseable {

        private final HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();

        private final AtomicBoolean running = new AtomicBoolean(true);

        private final Map<String, List<Double>> samples = new LinkedHashMap<>();

        /** 每个指标第一次失败的原因，用于回答「这一维为什么没数据」 */
        private final Map<String, String> errors = Collections.synchronizedMap(new LinkedHashMap<>());

        private Thread thread;

        private int rounds;

        /**
         * @param available 探测到的可用指标；null 表示探测失败，按全部指标尽力采样
         */
        ResourceSampler(Set<String> available) {
            for (MetricDef d : METRICS) {
                if (available == null || available.contains(d.name())) {
                    samples.put(d.name(), Collections.synchronizedList(new ArrayList<>()));
                }
            }
        }

        void start() {
            thread = Thread.ofVirtual().name("metrics-sampler").start(this::loop);
        }

        private void loop() {
            while (running.get()) {
                rounds++;
                for (MetricDef d : METRICS) {
                    List<Double> bucket = samples.get(d.name());
                    if (bucket == null) {
                        continue;   // 探测阶段已确认该指标不存在
                    }
                    Double v = fetch(d.name());
                    if (v != null) {
                        bucket.add(v);
                    }
                }
                try {
                    Thread.sleep(SAMPLE_INTERVAL_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        private Double fetch(String name) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(METRICS_BASE + "/" + name))
                        .timeout(Duration.ofSeconds(2))
                        .GET()
                        .build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    errors.putIfAbsent(name, "HTTP " + resp.statusCode());
                    return null;
                }
                Double v = extractValue(resp.body());
                if (v == null) {
                    errors.putIfAbsent(name, "响应里没解析出 value");
                }
                return v;
            } catch (InterruptedException e) {
                // 关闭时被打断，不是采样失败——别把它写进「采集失败明细」
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                errors.putIfAbsent(name, e.getClass().getSimpleName() + ": " + e.getMessage());
                return null;
            }
        }

        @Override
        public void close() {
            running.set(false);
            // 不 interrupt：采样线程很可能正卡在 client.send() 上，打断会在报告里留下一条
            // 假的「InterruptedException: null」失败记录（上一轮实测真的出现过这行）。
            // 置位后它最多再等一个请求超时就自己退出，join 到它退出再返回。
            if (thread != null) {
                try {
                    thread.join(SAMPLE_INTERVAL_MS + 2500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // ======================= Kafka 位点采样 =======================

    /**
     * 一次位点快照。
     *
     * @param atMillis  采样时刻
     * @param end       各分区 LOG-END-OFFSET 之和 = 累计写进 Kafka 的条数
     * @param committed 各分区 CURRENT-OFFSET 之和 = 累计消费并提交的条数
     * @param lag       两者之差 = 还堆在 Kafka 里没处理的条数
     * @param perPart   分区号 → {committed, end}，用来解释「为什么只有分区 0 在动」
     */
    private record OffsetSample(long atMillis, long end, long committed, long lag,
                                Map<Integer, long[]> perPart) {
    }

    /**
     * 压测期间同步盯住消费组位点。
     *
     * <p><b>为什么不用 {@code docker exec kafka-consumer-groups.sh}：</b>
     * 那条命令每次都要起一个 JVM，实测 1~2 秒，比 500ms 的采样间隔还长，
     * 采出来的点既稀疏又错位，两次执行之间发生的真实变化全丢了。
     * AdminClient 是常驻连接，一次采样两个 RPC，毫秒级完成。
     *
     * <p><b>为什么必须由程序算，而不是人眼看两次输出：</b>
     * 压测只跑 10 秒，积压峰值只存在于结束那一瞬间；等人工把命令粘进终端按回车，
     * 早就清零了。只有采样线程贴着压测一起跑，才抓得到这条曲线。
     */
    private static final class KafkaLagSampler implements AutoCloseable {

        private final AdminClient admin;

        private final List<OffsetSample> samples = Collections.synchronizedList(new ArrayList<>());

        private final AtomicBoolean running = new AtomicBoolean(true);

        /** 第一次失败的原因，报告里要交代「为什么一条位点都没采到」 */
        private final AtomicReference<String> error = new AtomicReference<>();

        private Thread thread;

        KafkaLagSampler() {
            Properties p = new Properties();
            p.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BOOTSTRAP);
            // 默认 30s / 60s：broker 一旦卡住，采样线程会被挂住一整分钟，报告里就是一段空白，
            // 压测结束后还要再白等一分钟。压到 2~3 秒，卡住就记失败继续往下走。
            p.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "2000");
            p.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "3000");
            p.put(AdminClientConfig.CLIENT_ID_CONFIG, "cityflow-lag-watch");
            this.admin = AdminClient.create(p);
        }

        void start() {
            thread = Thread.ofVirtual().name("kafka-lag-sampler").start(this::loop);
        }

        /** 同步抓一次，用于开闸前建立 t0 基线 */
        void sampleNow() {
            OffsetSample s = snapshot();
            if (s != null) {
                samples.add(s);
            }
        }

        private void loop() {
            while (running.get()) {
                sampleNow();
                try {
                    Thread.sleep(KAFKA_SAMPLE_INTERVAL_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        /**
         * 抓一次：先拿消费组在各分区的已提交位点，再拿各分区末尾位点，相减得积压。
         *
         * <p>两次 RPC 之间差几毫秒，末尾位点会略新于组位点，因此 lag 天然偏大一点点。
         * 对「几千条/秒」这个量级可以忽略。
         */
        private OffsetSample snapshot() {
            try {
                Map<TopicPartition, OffsetAndMetadata> committed =
                        admin.listConsumerGroupOffsets(KAFKA_GROUP)
                                .partitionsToOffsetAndMetadata()
                                .get(2, TimeUnit.SECONDS);

                Map<TopicPartition, OffsetSpec> wanted = new LinkedHashMap<>();
                for (TopicPartition tp : committed.keySet()) {
                    if (KAFKA_TOPIC.equals(tp.topic())) {
                        wanted.put(tp, OffsetSpec.latest());
                    }
                }
                if (wanted.isEmpty()) {
                    error.set("消费组 " + KAFKA_GROUP + " 在主题 " + KAFKA_TOPIC + " 上没有位点记录");
                    return null;
                }

                Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> ends =
                        admin.listOffsets(wanted).all().get(2, TimeUnit.SECONDS);

                long endSum = 0;
                long committedSum = 0;
                Map<Integer, long[]> perPart = new LinkedHashMap<>();
                for (TopicPartition tp : wanted.keySet()) {
                    OffsetAndMetadata om = committed.get(tp);
                    // 从未提交过的分区 offset 是 -1，按 0 处理，否则 lag 会凭空多出一整段
                    long c = (om == null || om.offset() < 0) ? 0 : om.offset();
                    ListOffsetsResult.ListOffsetsResultInfo info = ends.get(tp);
                    long e = info == null ? 0 : info.offset();
                    endSum += e;
                    committedSum += c;
                    perPart.put(tp.partition(), new long[]{c, e});
                }
                return new OffsetSample(System.currentTimeMillis(), endSum, committedSum,
                        Math.max(0, endSum - committedSum), perPart);
            } catch (Exception e) {
                error.compareAndSet(null, e.getClass().getSimpleName() + ": " + e.getMessage());
                return null;
            }
        }

        /**
         * 压测结束后继续采样，直到「不再有新消息写入 且 积压清零」。
         *
         * <p>判定用连续 3 个样本（约 1.5 秒）末尾位点不动且 lag 为 0，而不是单看 lag=0：
         * producer 有 linger.ms 和异步 flush，压测刚停的一瞬间末尾位点还会再涨一小段，
         * 这时 lag 很可能恰好扫过一次 0，只看一个点会提前收工。
         *
         * @return true 表示在超时前消化完；false 表示等满仍未清零
         */
        boolean awaitDrained() {
            long deadline = System.currentTimeMillis() + DRAIN_TIMEOUT_SECONDS * 1000L;
            int quietRounds = 0;
            OffsetSample prev = null;
            while (running.get() && System.currentTimeMillis() < deadline) {
                OffsetSample cur = latest();
                if (cur != null && prev != null && cur.end() == prev.end() && cur.lag() == 0) {
                    quietRounds++;
                    if (quietRounds >= 3) {
                        return true;
                    }
                } else {
                    quietRounds = 0;
                }
                prev = cur;
                try {
                    Thread.sleep(KAFKA_SAMPLE_INTERVAL_MS);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return false;
        }

        OffsetSample latest() {
            synchronized (samples) {
                return samples.isEmpty() ? null : samples.get(samples.size() - 1);
            }
        }

        List<OffsetSample> all() {
            synchronized (samples) {
                return new ArrayList<>(samples);
            }
        }

        String error() {
            return error.get();
        }

        @Override
        public void close() {
            running.set(false);
            // 顺序不能反：先等采样线程退出，再关 admin。
            // 反过来的话线程会拿着已关闭的 client 抛一串异常，全被记进 error，报告里就是假失败原因。
            // 同样不 interrupt —— 打断会掐断正在飞的 RPC。
            if (thread != null) {
                try {
                    thread.join(KAFKA_SAMPLE_INTERVAL_MS + 2500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            try {
                admin.close(Duration.ofSeconds(2));
            } catch (Exception ignore) {
                // 关闭超时不影响已经采到的样本
            }
        }
    }

    /**
     * 从 actuator 的 JSON 里抠出 measurements[0].value。
     *
     * <p>返回体形如：{"name":"process.cpu.usage","measurements":[{"statistic":"VALUE","value":0.45}]}
     * 不引 Jackson——actuator 的响应结构固定，游标解析足够，没必要为一行取值挂个序列化框架。
     */
    private static Double extractValue(String json) {
        int key = json.indexOf("\"value\"");
        if (key < 0) {
            return null;
        }
        int colon = json.indexOf(':', key);
        if (colon < 0) {
            return null;
        }
        int s = colon + 1;
        while (s < json.length() && Character.isWhitespace(json.charAt(s))) {
            s++;
        }
        int e = s;
        while (e < json.length() && "-+.0123456789eE".indexOf(json.charAt(e)) >= 0) {
            e++;
        }
        if (e == s) {
            return null;
        }
        try {
            return Double.parseDouble(json.substring(s, e));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    // ======================= 统计 =======================

    private static String buildReport(long wallMs, int success, int failed,
                                      int clientError, int serverError, int rateLimited,
                                      List<Long> latencies) {

        StringBuilder sb = new StringBuilder();
        sb.append("==============================================\n");
        sb.append(" 压测结果（客户端侧）\n");
        sb.append("==============================================\n");

        double seconds = wallMs / 1000.0;
        double qps = seconds > 0 ? success / seconds : 0;
        int totalIssued = success + failed;

        sb.append(String.format("实际发出    : %d  （上限 %d%s）%n",
                totalIssued, TOTAL, DURATION_SECONDS > 0 ? "，时限 " + DURATION_SECONDS + "s" : ""));
        sb.append(String.format("总耗时      : %.2f s%n", seconds));
        sb.append(String.format("成功        : %d%n", success));
        sb.append(String.format("失败        : %d%n", failed));
        sb.append(String.format("  ├ 4xx     : %d%n", clientError));
        if (rateLimited > 0) {
            sb.append(String.format("  │  └ 429  : %d   （被网关限流挡住）%n", rateLimited));
        }
        sb.append(String.format("  └ 5xx     : %d%n", serverError));
        sb.append(String.format("成功率      : %.2f%%%n", 100.0 * success / Math.max(1, totalIssued)));
        sb.append(String.format("吞吐量 QPS  : %.1f   （按成功数算）%n", qps));
        sb.append('\n');

        if (!latencies.isEmpty()) {
            List<Long> sorted = new ArrayList<>(latencies);
            Collections.sort(sorted);
            sb.append("延迟分布（毫秒）:\n");
            sb.append(String.format("  最小      : %d%n", pct(sorted, 0.00)));
            sb.append(String.format("  P50       : %d%n", pct(sorted, 0.50)));
            sb.append(String.format("  P90       : %d%n", pct(sorted, 0.90)));
            sb.append(String.format("  P95       : %d%n", pct(sorted, 0.95)));
            sb.append(String.format("  P99       : %d%n", pct(sorted, 0.99)));
            sb.append(String.format("  最大      : %d%n", pct(sorted, 1.00)));
            sb.append(String.format("  平均      : %.1f%n",
                    sorted.stream().mapToLong(Long::longValue).average().orElse(0)));
            sb.append(String.format("  样本数    : %d%n", sorted.size()));
        }

        sb.append('\n');
        sb.append("判读提示:\n");
        sb.append("  - 平均 ≫ 最小 → 大部分时间在排队，不是计算\n");
        sb.append("  - P99 抬升但无错误 → 已贴饱和点，加压只涨延迟\n");
        sb.append("  - 出现 5xx 或超时 → 某处资源已耗尽\n");

        return sb.toString();
    }

    private static String buildResourceSection(ResourceSampler s) {

        StringBuilder sb = new StringBuilder();
        sb.append('\n');
        sb.append("==============================================\n");
        sb.append(" 服务端资源占用（压测期间每 ").append(SAMPLE_INTERVAL_MS).append("ms 采样）\n");
        sb.append("==============================================\n");

        boolean any = false;
        double connActiveMax = -1;
        double connPendingMax = -1;
        double threadBusyMax = -1;
        double threadMax = -1;

        for (MetricDef d : METRICS) {
            List<Double> raw = s.samples.get(d.name());
            List<Double> copy;
            if (raw == null) {
                continue;
            }
            synchronized (raw) {
                copy = new ArrayList<>(raw);
            }
            if (copy.isEmpty()) {
                continue;
            }
            any = true;

            double sum = 0;
            double max = -Double.MAX_VALUE;
            for (double v : copy) {
                sum += v;
                max = Math.max(max, v);
            }
            double avg = sum / copy.size();

            sb.append(String.format("  %s：均值 %.1f%s，峰值 %.1f%s（%d 个样本）%n",
                    d.label(), avg / d.divisor(), d.unit(), max / d.divisor(), d.unit(), copy.size()));

            switch (d.name()) {
                case "hikaricp.connections.active" -> connActiveMax = max;
                case "hikaricp.connections.pending" -> connPendingMax = max;
                case "tomcat.threads.busy" -> threadBusyMax = max;
                case "tomcat.threads.config.max" -> threadMax = max;
                default -> {
                }
            }
        }

        sb.append(String.format("  （共 %d 轮采样）%n", s.rounds));

        if (!s.errors.isEmpty()) {
            sb.append("\n 采集失败明细（首次原因）:\n");
            for (Map.Entry<String, String> e : s.errors.entrySet()) {
                sb.append("  - ").append(e.getKey()).append(" → ").append(e.getValue()).append('\n');
            }
        }

        if (!any) {
            sb.append("\n  未采集到任何指标，资源维度缺失。客户端延迟与吞吐数据仍然有效。\n");
            return sb.toString();
        }

        sb.append('\n');
        sb.append("关键资源占用:\n");
        if (threadMax > 0 && threadBusyMax >= 0) {
            sb.append(String.format("  Tomcat 线程占用率峰值: %.1f%%  （忙 %.0f / 上限 %.0f）%n",
                    100.0 * threadBusyMax / threadMax, threadBusyMax, threadMax));
        }
        if (connActiveMax >= 0) {
            sb.append(String.format("  Hikari 连接池峰值占用: %.0f 条活跃", connActiveMax));
            if (connPendingMax > 0) {
                sb.append(String.format("，%.0f 个请求在等连接", connPendingMax));
            }
            sb.append('\n');
        }

        sb.append('\n');
        sb.append("瓶颈判定:\n");
        if (connPendingMax > 0) {
            sb.append("  → 出现「等待连接」：Hikari 连接池已饱和，是当前主瓶颈。\n");
            sb.append("    此时加 Tomcat 线程、开虚拟线程都无效，只能扩连接池或减少单请求查询次数。\n");
        } else if (connActiveMax >= 9) {
            sb.append("  → 活跃连接峰值贴顶但尚未排队，再往上加压就会开始等连接。\n");
        } else {
            sb.append("  → 连接池未饱和，瓶颈不在数据库连接。\n");
        }
        if (threadMax > 0 && threadBusyMax >= threadMax * 0.9) {
            sb.append("  → Tomcat 忙线程接近上限，线程池也已打满。\n");
        }

        return sb.toString();
    }

    // ======================= Kafka 段报告 =======================

    /**
     * 把位点曲线变成人话：入队多快、消费多快、积压堆了多少。
     *
     * <p>三个数字的取法不同，不能混：
     * <ul>
     *   <li><b>入队速率</b> = 压测窗口内末尾位点的增量 / 窗口时长 → 反映入口压力</li>
     *   <li><b>消费速率</b> = 积压峰值之后 committed 的增量 / 排空耗时 → 反映消费者能力</li>
     *   <li><b>单分区速率</b> = 消费速率 / 有数据的分区数 → 真正的工程指标</li>
     * </ul>
     * 第三个才是能跟改造前 458 条/秒直接对比的数：那 458 也是单分区、单线程测出来的。
     */
    private static String buildKafkaSection(KafkaLagSampler s, long t0Millis, long t1Millis,
                                            boolean drained) {

        List<OffsetSample> list = s.all();

        StringBuilder sb = new StringBuilder();
        sb.append('\n');
        sb.append("==============================================\n");
        sb.append(" Kafka 消费速率（与压测同步采样位点）\n");
        sb.append("==============================================\n");
        sb.append(String.format("消费组    : %s%n", KAFKA_GROUP));
        sb.append(String.format("主题      : %s%n", KAFKA_TOPIC));
        sb.append(String.format("采样      : 每 %dms 一次，共 %d 个样本%n",
                KAFKA_SAMPLE_INTERVAL_MS, list.size()));

        if (list.size() < 2) {
            sb.append("\n  ! 样本不足 2 个，算不出速率。\n");
            if (s.error() != null) {
                sb.append("  原因: ").append(s.error()).append('\n');
            }
            return sb.toString();
        }

        OffsetSample t0 = nearest(list, t0Millis);
        OffsetSample t1 = nearest(list, t1Millis);
        OffsetSample last = list.get(list.size() - 1);

        // 分区明细：直接回答「为什么只有分区 0 在动」
        sb.append("\n分区明细（末次快照）:\n");
        sb.append("  分区      已消费        写入总量         积压\n");
        for (Map.Entry<Integer, long[]> e : last.perPart().entrySet()) {
            long c = e.getValue()[0];
            long en = e.getValue()[1];
            sb.append(String.format("  %-4d %,12d  %,12d  %,10d%n",
                    e.getKey(), c, en, Math.max(0, en - c)));
        }

        // 入队速率：压测窗口内末尾位点的增速
        double winSec = Math.max(0.001, (t1.atMillis() - t0.atMillis()) / 1000.0);
        double inRate = (t1.end() - t0.end()) / winSec;

        // 积压峰值：它之后的下降段才是纯消费，之前那段被「有多少条可拉」限制
        int peakIdx = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).lag() > list.get(peakIdx).lag()) {
                peakIdx = i;
            }
        }
        OffsetSample peak = list.get(peakIdx);
        boolean noBacklog = peak.lag() <= 0;

        // 压测期间的「实际消费速率」：已消化量 = 入队量 − 压测结束时的剩余积压。
        // 不能用后面的排空速率代替 —— 排空段是压测客户端停掉、CPU 空出来之后的速度，
        // 拿它算积压增长会低估一半以上（实测：真值 3,836 条/秒，误用排空速率算出 1,464）。
        long produced = t1.end() - t0.end();
        long consumedInWindow = Math.max(0, produced - peak.lag());
        double loadRate = winSec > 0 ? consumedInWindow / winSec : 0;

        sb.append('\n');
        sb.append(String.format("压测期间（%.2f s）:%n", winSec));
        sb.append(String.format("  入队速率 : %,.0f 条/秒   （末尾位点 %,d → %,d，共 %,d 条）%n",
                inRate, t0.end(), t1.end(), produced));
        sb.append(String.format("  消费速率 : %,.0f 条/秒   （同期消化 %,d 条；此时压测客户端还在抢 CPU）%n",
                loadRate, consumedInWindow));
        sb.append(String.format("  积压峰值 : %,d 条   （第 %.1f 秒）%n",
                peak.lag(), (peak.atMillis() - t0.atMillis()) / 1000.0));
        sb.append(String.format("  积压增速 : %,.0f 条/秒   （入队 − 同期消费，对上峰值说明数据自洽）%n",
                inRate - loadRate));

        sb.append('\n');
        if (noBacklog) {
            sb.append("消费速率:\n");
            sb.append("  全程积压为 0 —— 消费者始终追得上，进多少吃多少，lag 长不起来。\n");
            sb.append(String.format("  此时消费能力 ≥ 入队 %.0f 条/秒，上限测不出来（没有积压可供消化）。%n", inRate));
            sb.append("  想把上限压出来，只能加大并发或延长压测，让入队速度超过消费速度。\n");
            return sb.toString();
        }

        double drainSec = (last.atMillis() - peak.atMillis()) / 1000.0;
        double outRate = drainSec > 0.2 ? (last.committed() - peak.committed()) / drainSec : 0;

        sb.append(String.format("消费速率（积压 %,d 条 → %s，耗时 %.1f s）:%n",
                peak.lag(), drained ? "清零" : "末次采样", drainSec));
        sb.append(String.format("  平均       : %,.0f 条/秒%n", outRate));

        // 瞬时速率：相邻样本差值，用来看批量写是匀速还是有长尾停顿
        List<Double> inst = new ArrayList<>();
        for (int i = 1; i < list.size(); i++) {
            long dt = list.get(i).atMillis() - list.get(i - 1).atMillis();
            long dc = list.get(i).committed() - list.get(i - 1).committed();
            // dc < 0 是 rebalance 导致的位点回退，不是真实消费，剔除
            if (dt > 0 && dc >= 0) {
                inst.add(dc * 1000.0 / dt);
            }
        }
        if (!inst.isEmpty()) {
            Collections.sort(inst);
            sb.append(String.format("  瞬时中位数 : %,.0f 条/秒%n", inst.get(inst.size() / 2)));
            sb.append(String.format("  瞬时峰值   : %,.0f 条/秒%n", inst.get(inst.size() - 1)));
        }

        int activeParts = 0;
        for (long[] v : last.perPart().values()) {
            if (v[1] > 0) {
                activeParts++;
            }
        }
        int totalParts = last.perPart().size();
        double perPartRate = activeParts > 0 ? outRate / activeParts : outRate;
        sb.append(String.format("  折算单分区 : %,.0f 条/秒   （%d 个分区，有数据 %d 个）%n",
                perPartRate, totalParts, activeParts));

        sb.append('\n');
        sb.append("判读:\n");
        if (inRate > loadRate) {
            sb.append("  - 入队 > 消费：削峰生效，差额堆在 Kafka 里，用户侧早已拿到 202。\n");
            sb.append(String.format("  - 按压测期间差值 %.0f 条/秒，持续压 1 分钟会堆约 %,d 条积压。%n",
                    inRate - loadRate, Math.round((inRate - loadRate) * 60)));
            if (loadRate > 0 && outRate > loadRate * 1.15) {
                sb.append(String.format("  - 客户端停掉后消费涨到 %.0f 条/秒（+%.0f%%）："
                                + "压测机和消费者在同一台机器上抢 CPU，%n",
                        outRate, (outRate / loadRate - 1) * 100));
                sb.append("    线上真实能力介于两者之间，写结论时取偏保守的那个。\n");
            }
        } else {
            sb.append("  - 消费 ≥ 入队：消费者不是瓶颈，这一层没有削峰压力可言。\n");
        }

        // 口径警告必须留在报告里：这个倍数很容易被误读成「落库提升 N 倍」
        sb.append(String.format("  - 对比改造前 %.0f 条/秒：%.1f 倍（位点推进口径）。%n",
                BASELINE_RATE_BEFORE, perPartRate / BASELINE_RATE_BEFORE));
        sb.append(String.format("    口径警告：改造前 458 是「每条都真写」的落库速率，这里的 %.0f 是「位点推进」速率，%n",
                perPartRate));
        sb.append("    两者之间夹着一个 INSERT IGNORE —— 固定单司机压测时 (driver_id, reported_at)\n");
        sb.append("    唯一键大量冲突，跳过的行不写盘但位点照常前进。要测真落库，必须轮换 driverId。\n");

        if (activeParts > 0 && activeParts < totalParts) {
            sb.append(String.format("  - 只有 %d/%d 个分区有数据：producer 的 key 是 driverId，"
                    + "压测固定打同一个司机，%n", activeParts, totalParts));
            sb.append("    所以部分消费线程必然空转。这是压测场景的必然，不是配置错误；\n");
            sb.append(String.format("    理论上限 %,.0f 条/秒（单分区 × %d），但几个分区共享同一份 CPU\n",
                    perPartRate * totalParts, totalParts));
            sb.append("    和同一个 Hikari 池，实际扩不到这个倍数。只当量级参考，不要写进结论。\n");
        }
        if (!drained) {
            sb.append(String.format("  - 等满 %d 秒积压仍未清零：消费速度确实顶不上，还得继续优化。%n",
                    DRAIN_TIMEOUT_SECONDS));
        }
        return sb.toString();
    }

    /** 找时间上最接近 target 的样本，用于把「压测起止时刻」对齐到采样点 */
    private static OffsetSample nearest(List<OffsetSample> list, long target) {
        OffsetSample best = list.get(0);
        long bestDiff = Math.abs(best.atMillis() - target);
        for (OffsetSample s : list) {
            long d = Math.abs(s.atMillis() - target);
            if (d < bestDiff) {
                bestDiff = d;
                best = s;
            }
        }
        return best;
    }

    private static long pct(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        int idx = (int) Math.min(sorted.size() - 1L, Math.round(p * (sorted.size() - 1)));
        return sorted.get(idx);
    }
}
