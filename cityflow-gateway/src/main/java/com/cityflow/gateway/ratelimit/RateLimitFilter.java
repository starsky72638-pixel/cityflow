package com.cityflow.gateway.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关限流：Redis 令牌桶，按「用户优先、无用户降级到 IP」取 key。
 *
 * <p><b>为什么不用内置的 RequestRateLimiter：</b>
 * 它拒绝请求时只做 {@code setStatusCode(429) + setComplete()}，不写响应体，
 * 前端拿到一个空 body 只能显示「网络错误」。要在 429 上带
 * {@code code / retryAfter / path} 就必须自己控制响应，所以这里直接调
 * 同一套 Redis 令牌桶（逻辑与官方 {@code request_rate_limiter.lua} 一致），
 * 换来自定义的 JSON body。
 *
 * <p><b>为什么 Redis 挂了要放行而不是拒绝：</b>
 * 限流是「保护下游」的附加能力。如果 Redis 抖动就让全网请求 429，
 * 等于限流组件自己变成了新的单点故障，损失远大于被压垮。
 * 所以 {@code onErrorResume} 一律放行并打 warn——宁可短暂失去保护，也不能全站不可用。
 *
 * <p><b>key 的粒度：</b>{@code routeId + 用户/IP}，不是全局一个桶。
 * 全局桶会让一个刷接口的用户把所有人的配额吃光；按路由分开之后，
 * 叫车接口被限不影响查订单接口。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitFilter implements GlobalFilter, Ordered {

    private static final RedisScript<Long> TOKEN_BUCKET =
            RedisScript.of(TokenBucketScript.LUA, Long.class);

    /** Redis key 前缀，与 docs/00-infra-setup-plan.md 里 cf:rate:gw:* 的约定一致 */
    private static final String TOKENS_PREFIX = "cf:rate:gw:tokens:";
    private static final String TS_PREFIX = "cf:rate:gw:ts:";

    private final ReactiveStringRedisTemplate redis;
    private final RateLimitProperties props;
    private final ObjectMapper objectMapper;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!props.isEnabled()) {
            return chain.filter(exchange);
        }

        String path = exchange.getRequest().getPath().value();
        if (isWhitelisted(path)) {
            return chain.filter(exchange);
        }

        String bucketKey = resolveBucketKey(exchange);
        List<String> keys = List.of(TOKENS_PREFIX + bucketKey, TS_PREFIX + bucketKey);
        List<String> args = List.of(
                String.valueOf(props.getReplenishRate()),
                String.valueOf(props.getBurstCapacity()),
                // 秒 + 三位小数，够到毫秒精度；Lua 里直接乘 rate 就是令牌数
                String.format("%.3f", System.currentTimeMillis() / 1000.0),
                String.valueOf(props.getRequestedTokens()));

        return redis.execute(TOKEN_BUCKET, keys, args)
                .next()
                .map(v -> v != null && v == 1L)
                // Redis 返回空（脚本没返回值）时按放行处理，理由同上面的类注释
                .defaultIfEmpty(true)
                .onErrorResume(e -> {
                    log.warn("限流脚本执行失败，本次放行: {}", e.toString());
                    return Mono.just(true);
                })
                .flatMap(allowed -> Boolean.TRUE.equals(allowed)
                        ? chain.filter(exchange)
                        : reject(exchange, path));
    }

    /**
     * 桶的 key：路由 + 身份。
     *
     * <p>三级维度按 docs/01 第 3.2 节：优先用户（有登录态才限得住单个用户），
     * 没有 {@code X-User-Id} 时降级到 IP（覆盖登录、验证码这类未登录接口）。
     * 按城市限流需要业务先定 X-City-Id 的语义，这轮不做。
     */
    private String resolveBucketKey(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route == null ? "default" : route.getId();

        String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");
        if (userId != null && !userId.isBlank()) {
            return routeId + ":u:" + userId;
        }

        InetSocketAddress addr = exchange.getRequest().getRemoteAddress();
        if (addr != null && addr.getAddress() != null) {
            String ip = addr.getAddress().getHostAddress();
            // 双栈环境下 loopback 会以 IPv6 形式出现（0:0:0:0:0:0:0:1），
            // 和 127.0.0.1 是两个不同的 key —— 同一个客户端从两条协议进来会各拿一个桶，
            // 等于限流阈值翻倍。统一归一成 IPv4。
            if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
                ip = "127.0.0.1";
            }
            return routeId + ":ip:" + ip;
        }
        return routeId + ":ip:unknown";
    }

    private boolean isWhitelisted(String path) {
        List<String> whitelist = props.getWhitelist();
        if (whitelist == null || whitelist.isEmpty()) {
            return false;
        }
        for (String prefix : whitelist) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 返回 429 + 结构化 body。
     *
     * <p>为什么不用 {@code setComplete()}：那样 body 是空的。这里直接
     * {@code writeWith} 把 JSON 写进去，前端能拿到 {@code code=RATE_LIMITED}
     * 和 {@code retryAfter}，可以显示「请 1 秒后重试」而不是白屏。
     */
    private Mono<Void> reject(ServerWebExchange exchange, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        // 标准头，curl / 压测工具 / 网关都认；body 里再带一份方便前端直接读
        response.getHeaders().set("Retry-After", "1");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "RATE_LIMITED");
        body.put("message", "请求过于频繁，请稍后重试");
        body.put("retryAfter", 1);
        body.put("path", path);
        body.put("timestamp", System.currentTimeMillis());

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (Exception e) {
            // 序列化失败也要给出可解析的 body，不能让前端拿到空响应
            bytes = "{\"code\":\"RATE_LIMITED\",\"retryAfter\":1}".getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        // 必须早于 NettyRoutingFilter（Integer.MAX_VALUE）：
        // 被限流的请求不应该占下游连接、也不应该算进下游的 QPS。
        return -100;
    }
}
