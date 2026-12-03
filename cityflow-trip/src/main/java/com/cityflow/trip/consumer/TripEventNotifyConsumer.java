package com.cityflow.trip.consumer;

import com.cityflow.trip.event.TripEventPayload;
import com.cityflow.trip.service.TripEventLogWriter;
import com.cityflow.trip.service.TripEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * 订单事件通知消费者。消费组 {@code cg-trip-notify}。
 *
 * <p>与审计消费者订阅【同一个 topic】，但用【不同的 group】，
 * 所以 Kafka 会给这个组单独投递一份全量消息，两边的 offset 完全独立。
 *
 * <p>这就是「一发多订」：
 * <ul>
 *   <li>audit 组挂了 → notify 照常收，通知不受影响</li>
 *   <li>notify 积压 → audit 照常收，不影响审计</li>
 *   <li>新增一个 stats 组 → trip 服务一行代码都不用改</li>
 * </ul>
 *
 * <p>阶段 4 里「发通知」只打日志。真实项目这一步会调短信/推送网关，
 * 而那是个典型的外部依赖——正因为如此，它更不应该和审计混在一个组里：
 * 短信网关超时会把审计也拖下水。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripEventNotifyConsumer {

    public static final String GROUP_ID = "cg-trip-notify";

    /** 只有这几个事件需要通知用户，其余忽略 */
    private static final Set<String> NOTIFY_EVENTS = Set.of(
            "trip.dispatching",
            "trip.accepted",
            "trip.arrived",
            "trip.completed",
            "trip.cancelled"
    );

    private final TripEventLogWriter tripEventLogWriter;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = TripEventPublisher.TOPIC, groupId = GROUP_ID)
    public void consume(String message) {

        TripEventPayload payload;
        try {
            payload = objectMapper.readValue(message, TripEventPayload.class);
        } catch (Exception e) {
            log.error("消息解析失败，丢弃 group={}, message={}", GROUP_ID, message, e);
            return;
        }

        boolean firstTime = tripEventLogWriter.write(payload, message, GROUP_ID);

        if (!firstTime) {
            log.warn("重复消费已跳过 eventId={}, group={}", payload.eventId(), GROUP_ID);
            return;
        }

        // 只对需要通知的事件类型做动作，其余事件只记审计不推送。
        // 「消费到不认识的类型就忽略」是消费者必须有的能力：
        // 生产者加新事件类型时，老消费者不应该报错。
        if (!NOTIFY_EVENTS.contains(payload.eventType())) {
            log.debug("事件类型无需通知，跳过 type={}, group={}", payload.eventType(), GROUP_ID);
            return;
        }

        // 真实场景：调短信/App Push 网关
        log.info("[模拟推送] 订单 {} 状态变为 {}，通知乘客 {} / 司机 {}",
                payload.tripNo(), payload.eventType(), payload.passengerId(), payload.driverId());
    }
}
