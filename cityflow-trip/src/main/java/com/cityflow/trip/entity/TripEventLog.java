package com.cityflow.trip.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单事件消费记录，对应 cf_trip.trip_event_log 表。
 *
 * <p>既是审计记录，也是幂等记录——唯一索引 {@code (event_id, consumer_group)}
 * 决定了「同一条消息在同一个组里只能落一行」。
 */
@Data
@TableName("trip_event_log")
public class TripEventLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 事件唯一ID，来自消息体 */
    private String eventId;

    /** 事件类型 */
    private String eventType;

    private Long tripId;

    private String tripNo;

    private Integer fromStatus;

    private Integer toStatus;

    private Integer operatorType;

    private Long operatorId;

    /**
     * 消费组名。
     * 显式写 @TableField 是因为 consumer_group 在部分 MySQL 版本里
     * 与保留字 group 组合容易出歧义，显式指定最稳。
     */
    @TableField("consumer_group")
    private String consumerGroup;

    /** 原始消息全文（JSON），出问题时不用去 Kafka 捞 */
    private String payload;

    /** 事件发生时间（业务时间），不是消费时间 */
    private LocalDateTime occurredAt;

    /** 消费时间，数据库默认值填充 */
    private LocalDateTime consumedAt;
}
