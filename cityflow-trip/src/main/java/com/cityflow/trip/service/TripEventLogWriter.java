package com.cityflow.trip.service;

import com.cityflow.trip.entity.TripEventLog;
import com.cityflow.trip.event.TripEventPayload;
import com.cityflow.trip.mapper.TripEventLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 事件消费记录写入器（审计 + 幂等）。
 *
 * <p>抽出来的原因：每个消费组都要「写一条记录 + 靠唯一索引去重」，
 * 逻辑完全一样，只有 group 名不同。抽成一个组件，各消费者只管自己的业务动作。
 *
 * <p>为什么不抽一个抽象消费者基类：Spring 的 @KafkaListener 在继承场景下
 * 容易出「父类方法被子类重复注册」的问题，而组合（注入这个组件）没有这类坑。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TripEventLogWriter {

    private final TripEventLogMapper tripEventLogMapper;

    /**
     * 写一条消费记录。
     *
     * @return true  = 首次消费，已落库
     *         false = 重复消费，被唯一索引挡住（正常情况，不是错误）
     */
    public boolean write(TripEventPayload payload, String rawMessage, String consumerGroup) {

        TripEventLog eventLog = new TripEventLog();
        eventLog.setEventId(payload.eventId());
        eventLog.setEventType(payload.eventType());
        eventLog.setTripId(payload.tripId());
        eventLog.setTripNo(payload.tripNo());
        eventLog.setFromStatus(payload.fromStatus());
        eventLog.setToStatus(payload.toStatus());
        eventLog.setOperatorType(payload.operatorType());
        eventLog.setOperatorId(payload.operatorId());
        eventLog.setConsumerGroup(consumerGroup);
        eventLog.setPayload(rawMessage);
        eventLog.setOccurredAt(parseTime(payload.occurredAt()));

        try {
            tripEventLogMapper.insert(eventLog);
            return true;
        } catch (DuplicateKeyException e) {
            // (event_id, consumer_group) 唯一索引命中 = 这条消息这个组已处理过。
            // 必须返回而不是抛异常：抛出会让 Kafka 无限重试同一条消息并卡住分区。
            return false;
        }
    }

    /** 消息里的时间是纳秒精度，数据库是 DATETIME(3)，截到毫秒避免警告 */
    private LocalDateTime parseTime(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(iso).truncatedTo(ChronoUnit.MILLIS);
        } catch (Exception e) {
            log.warn("事件时间解析失败: {}", iso);
            return null;
        }
    }
}
