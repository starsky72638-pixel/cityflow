package com.cityflow.trip.service;

import com.cityflow.trip.event.TripEventPayload;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 订单事件发布器。
 *
 * <p><b>为什么用 @TransactionalEventListener 而不是直接在业务方法里 send：</b>
 *
 * <p>假设在事务内直接发消息，会出现这个局面：
 * <pre>
 *   1. 事务内 UPDATE trip SET status = 2   ← 已执行但未提交
 *   2. 发 Kafka 消息「订单已接单」          ← 消息立刻可见
 *   3. 事务回滚（比如后续 insert 唯一索引冲突）
 *   → 数据库里订单还是 status=1，但下游已经收到「已接单」并开始计费/通知
 * </pre>
 * 这是典型的「消息与数据不一致」，而且极难排查——下游行为看起来完全合理。
 *
 * <p>AFTER_COMMIT 把发送推迟到事务提交之后，事务回滚时事件根本不会触发。
 *
 * <p><b>代价</b>：提交后如果 Kafka 不可用，数据已落库、消息没发出。
 * 这需要「本地消息表 + 补偿任务」才能彻底解决（outbox pattern），
 * 阶段 4 先接受这个缺口，用错误日志暴露，阶段 5 再补。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripEventPublisher {

    /** topic 名，与 kafka-topics.sh 创建的一致 */
    public static final String TOPIC = "trip-event";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 事务提交后触发。
     *
     * <p>注意：这里【不能】再标 @Transactional——事务已经结束了，
     * 开新事务做发消息没有任何意义，只会多一个连接。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStatusChanged(TripEventPayload payload) {

        try {
            String json = objectMapper.writeValueAsString(payload);

            // 分区键用 tripId（不是 eventId）：
            // Kafka 只保证「同一分区内有序」，用 tripId 做 key 能保证
            // 同一张订单的所有状态事件落到同一分区，消费端看到的顺序
            // 一定是 派单→接单→到达→上车→完成，不会乱序。
            // 用 eventId 做 key 的话，每个事件随机分区，消费端可能先收到"完成"再收到"接单"。
            kafkaTemplate.send(TOPIC, String.valueOf(payload.tripId()), json)
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            log.error("发送订单事件失败 tripId={}, eventId={}, type={}",
                                    payload.tripId(), payload.eventId(), payload.eventType(), ex);
                            return;
                        }
                        log.info("订单事件已发送 tripId={}, type={}, partition={}, offset={}",
                                payload.tripId(), payload.eventType(),
                                result.getRecordMetadata().partition(),
                                result.getRecordMetadata().offset());
                    });

        } catch (Exception e) {
            // 序列化失败不能抛出：事务已经提交了，抛出也回滚不了数据，
            // 只会让调用方收到一个"业务失败"的错误提示——而实际上业务成功了
            log.error("序列化订单事件失败 tripId={}", payload.tripId(), e);
        }
    }
}
