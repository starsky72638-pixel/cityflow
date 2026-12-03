package com.cityflow.gateway.ratelimit;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 限流参数，对应 application.yml 里的 {@code cityflow.ratelimit.*}。
 *
 * <p>为什么用 {@code @ConfigurationProperties} 而不是 {@code @Value}：
 * 这几个参数经常要一起调（改阈值必然连带改桶容量），绑成一个对象能整体校验、
 * 也方便在 filter 里一次读取，避免每处 @Value 各写一遍默认值导致口径不一致。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cityflow.ratelimit")
public class RateLimitProperties {

    /** 总开关。关掉之后 filter 直接放行，不碰 Redis */
    private boolean enabled = true;

    /**
     * 稳态每秒放行数。
     *
     * <p>这个数的含义是「桶每秒补多少令牌」，不是「每秒最多通过多少请求」——
     * 有突发时实际能通过的会短时高于它（吃桶里的存量）。
     */
    private int replenishRate = 1500;

    /**
     * 桶容量，即允许的瞬时突发上限。
     *
     * <p>设置成 replenishRate 的 2 倍：线上流量有毛刺，桶太小会把正常波峰误杀；
     * 太大会让限流失效（一整秒的流量在头 10ms 全放过去）。
     */
    private int burstCapacity = 3000;

    /** 每个请求消耗的令牌数。重接口（如下单）可以调到 2~5 */
    private int requestedTokens = 1;

    /** 不限流的路径前缀。健康检查和指标端点必须放进来，否则 Prometheus 抓取会把自己限死 */
    private List<String> whitelist = new ArrayList<>();
}
