package com.cityflow.driver.service;

import com.cityflow.driver.dto.LocationReportPayload;
import com.cityflow.driver.exception.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

/**
 * 位置消息生产者。
 *
 * <p><b>分区键为什么是 driverId：</b>Kafka 只保证「分区内有序」。
 * 同一司机连续上报 A（旧）和 B（新），如果落到不同分区被两个消费者并行处理，
 * 可能 B 先写、A 后写，Redis 里最终留下旧位置——司机在系统里「倒退」了几百米。
 * 用 driverId 做 key，同一司机永远落同一分区，顺序就保住了。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocationProducer {

    public static final String TOPIC = "driver-location";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 发送位置消息。**只负责投递到 Kafka，不等消费者处理**。
     *
     * <p>注意这里是异步发送：broker 确认失败只会记日志，不影响已经返回给用户的 202。
     * 这是异步受理的固有代价——用户拿到的「已接收」不等于「已入库」。
     */
    public void send(LocationReportPayload payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            CompletableFuture<SendResult<String, String>> future =
                    kafkaTemplate.send(TOPIC, String.valueOf(payload.getDriverId()), json);

            future.whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("位置消息发送失败 driverId={}", payload.getDriverId(), ex);
                }
            });
        } catch (Exception e) {
            // 序列化失败属于代码问题，直接抛出让调用方看到 500
            throw new BizException(500, "位置消息序列化失败");
        }
    }
}
