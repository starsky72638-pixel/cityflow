package com.cityflow.trip.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 派单超时扫描器。
 *
 * <p>每 5 秒扫一次延迟队列，把到期的订单取出来判断是否需要自动取消。
 *
 * <p>为什么是「轮询」而不是「每个订单一个定时器」：
 * 十万张订单就是十万个定时器，内存和时间轮维护成本都会爆炸。
 * 用一个 ZSet 加一个毫秒级的范围查询，O(log N) 就能知道「谁到期了」，
 * 是延迟任务最经济的形式。
 *
 * <p>为什么间隔是 5 秒：超时判定本身不需要毫秒精度。5 秒的扫描间隔
 * 意味着订单最多比预期晚 5 秒被取消，业务上完全可接受，而数据库压力
 * 只有每秒扫一次的 1/5。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripTimeoutScanner {

    /** 每轮最多处理多少个，防止积压时一次性拉爆内存和数据库 */
    private static final int BATCH_SIZE = 100;

    private final TripDelayQueue tripDelayQueue;
    private final TripService tripService;

    @Scheduled(fixedDelay = 5000)
    public void scan() {

        List<Long> expired = tripDelayQueue.pollExpired(BATCH_SIZE);

        if (expired.isEmpty()) {
            return;
        }

        log.info("扫描到 {} 个到期订单", expired.size());

        int cancelled = 0;

        for (Long tripId : expired) {
            try {
                boolean done = tripService.cancelIfStillDispatching(tripId);

                // 无论是否真的取消了，都出队：
                //   - 取消了：任务完成
                //   - 没取消（已被接单/已取消/订单不存在）：任务已失效，留着只会每轮重复扫
                tripDelayQueue.cancel(tripId);

                if (done) {
                    cancelled++;
                }

            } catch (Exception e) {
                // 系统异常（数据库连不上等）：【不出队】，下一轮重试。
                // 如果这里也出队，一次数据库抖动就会导致一批订单永远不被取消。
                log.error("超时取消处理失败，保留待下轮重试 tripId={}", tripId, e);
            }
        }

        if (cancelled > 0) {
            log.info("本轮自动取消 {} 个超时订单", cancelled);
        }
    }
}
