package com.cityflow.trip.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 订单延迟队列（Redis ZSet）。
 *
 * <p>用途：派单后如果司机一直不接单，到期自动取消。
 *
 * <p><b>为什么用 Redis ZSet 而不是 Kafka：</b>
 * Kafka 没有原生延迟消息。要用它实现「60 秒后处理」，得自建延迟 topic
 * 加时间轮扫描，工程量是这个方案的 5 倍，延迟精度还更差。
 *
 * <p>ZSet 的 score 天然就是时间戳，{@code ZRANGEBYSCORE 0 now} 就是
 * 「所有已到期的任务」，语义完全吻合。这是用数据结构本身的能力，
 * 而不是硬套一个消息中间件。
 *
 * <p><b>为什么不需要分布式锁：</b>
 * 多个实例同时扫到同一个 tripId 时，都会尝试取消。但取消走的是
 * 「{@code WHERE status = 1} 的 CAS 更新」，只有一个能改成功，
 * 另一个影响行数为 0，什么也不会发生。幂等由数据库保证，不需要额外加锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripDelayQueue {

    private static final String KEY = "cf:trip:delay";

    private final StringRedisTemplate redisTemplate;

    /**
     * 投递一个延迟任务。
     *
     * @param tripId       订单ID
     * @param delaySeconds 多少秒后到期
     */
    public void schedule(Long tripId, long delaySeconds) {
        double score = nowSeconds() + delaySeconds;
        redisTemplate.opsForZSet().add(KEY, String.valueOf(tripId), score);
        log.debug("延迟任务入队 tripId={}, 到期时间={}", tripId, score);
    }

    /**
     * 移除一个延迟任务。
     *
     * <p>接单成功时立即调用，让它不必等到期被扫出来。
     * 不移除也不会出错（扫描时会发现状态已不是派单中），
     * 但会让扫描白跑，属于可以省掉的无效计算。
     */
    public void cancel(Long tripId) {
        Long removed = redisTemplate.opsForZSet().remove(KEY, String.valueOf(tripId));
        if (removed != null && removed > 0) {
            log.debug("延迟任务已移除 tripId={}", tripId);
        }
    }

    /**
     * 取出已到期的任务，最多 limit 个。
     *
     * <p>限制数量是必须的：如果积压了几万条，一次性全拉出来会把内存和
     * 数据库打爆。分页处理，每轮只取一批。
     */
    public List<Long> pollExpired(int limit) {
        Set<String> members = redisTemplate.opsForZSet()
                .rangeByScore(KEY, 0, nowSeconds(), 0, limit);

        if (members == null || members.isEmpty()) {
            return List.of();
        }

        return members.stream()
                .map(this::parseTripId)
                .filter(id -> id != null)
                .toList();
    }

    /** 当前时间的秒级浮点表示，与 ZSet score 精度一致 */
    private double nowSeconds() {
        return System.currentTimeMillis() / 1000.0;
    }

    private Long parseTripId(String raw) {
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException e) {
            log.warn("延迟队列成员不是合法订单ID: {}", raw);
            return null;
        }
    }
}
