package com.cityflow.trip.service;

import com.cityflow.trip.client.PricingClient;
import com.cityflow.trip.dto.QuoteRequest;
import com.cityflow.trip.dto.QuoteResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.stereotype.Service;

/**
 * 计价调用网关 —— 在 Feign 外面包一层熔断。
 *
 * <p><b>为什么用编程式 API 而不是 @CircuitBreaker 注解：</b>
 * <ol>
 *   <li>注解依赖 {@code resilience4j-spring-boot3}，Spring Cloud 的 starter
 *       不保证把它带进来，缺了就是 ClassNotFoundException</li>
 *   <li>注解靠 AOP 织入，而 Feign 客户端是运行时生成的动态代理，
 *       切面织不上——不报错、但熔断永远不生效，这是最难查的一类问题</li>
 *   <li>编程式没有「同类内部调用不走代理」的坑，行为完全可预期</li>
 * </ol>
 *
 * <p><b>为什么不把计价逻辑复制一份到 trip 兜底：</b>
 * 那等于规则两边各一份，改价必漏一处，阶段 2 拆 pricing 就白拆了。
 *
 * <p><b>降级策略：让订单能结束，把账留到后面补。</b>
 * 计价不可用时返回 null，调用方照常推进订单状态，只是 actual_fare 留空。
 * 业务连续性优先于单笔账目的准确性——订单卡在「行程中」出不来，
 * 比「这单费用待补算」严重得多：前者司机接不了下一单、乘客付不了款。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingGateway {

    /** 熔断器名，对应 application.yml 的 resilience4j.circuitbreaker.instances.pricing */
    private static final String CIRCUIT_NAME = "pricing";

    private final PricingClient pricingClient;
    private final CircuitBreakerFactory<?, ?> circuitBreakerFactory;

    /**
     * 调计价服务，失败时走降级。
     *
     * <p>{@code run(Supplier, Function<Throwable, T>)} 的第二个参数是降级函数：
     * 断路器打开、调用超时、抛异常，都会走到这里。
     */
    public QuoteResult quote(QuoteRequest req) {

        CircuitBreaker circuitBreaker = circuitBreakerFactory.create(CIRCUIT_NAME);

        return circuitBreaker.run(
                () -> pricingClient.quote(req),
                throwable -> {
                    log.error("计价服务不可用，降级返回 null cityId={}, distanceM={}, durationS={}, 原因={}",
                            req.getCityId(), req.getDistanceM(), req.getDurationS(),
                            throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
                    // 返回 null 而不是编一个价格：假价格会被写进订单，
                    // 事后根本分不清哪些是真的。留空 + 告警才是诚实做法。
                    return null;
                });
    }
}
