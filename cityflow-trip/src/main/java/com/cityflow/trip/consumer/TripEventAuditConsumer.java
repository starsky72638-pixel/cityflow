package com.cityflow.trip.consumer;

import com.cityflow.trip.event.TripEventPayload;
import com.cityflow.trip.service.TripEventLogWriter;
import com.cityflow.trip.service.TripEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 订单事件审计消费者。消费组 {@code cg-trip-audit}。
 *
 * <p>只做「记录」，不做业务判断。审计链路的失败不应该影响任何业务：
 * 如果它里面调了通知服务，通知超时会导致审计消息重新消费，
 * 把两个无关的故障串到一起。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripEventAuditConsumer {

    public static final String GROUP_ID = "cg-trip-audit";

    private final TripEventLogWriter tripEventLogWriter;
    private final ObjectMapper objectMapper;

    /**
     * 用 String 接收而不是直接反序列化成对象：
     * 上游改字段或混进脏消息时，直接反序列化会在容器层抛异常，
     * 重试 10 次仍失败，整条分区卡住。先收原文、自己解析，
     * 解析失败就丢掉这一条，不影响后续消息。
     */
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

        if (firstTime) {
            log.info("审计消费成功 eventId={}, type={}, tripId={}, group={}",
                    payload.eventId(), payload.eventType(), payload.tripId(), GROUP_ID);
        } else {
            log.warn("重复消费已跳过 eventId={}, group={}", payload.eventId(), GROUP_ID);
        }
    }
}
