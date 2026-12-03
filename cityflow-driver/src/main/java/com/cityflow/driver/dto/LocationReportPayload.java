package com.cityflow.driver.dto;

import lombok.Data;

/**
 * 位置上报的 Kafka 消息体。
 *
 * <p>字段全用基本类型 + 毫秒时间戳，不塞 BigDecimal / LocalDateTime：
 * 消息要在 producer 和 consumer 两个进程间序列化，类型越简单越不容易出坑。
 * 时间用 long 毫秒，消费端再转 LocalDateTime，规避时区和格式问题。
 */
@Data
public class LocationReportPayload {

    /** 司机ID，同时作为 Kafka 分区键 —— 同一司机的位置必须落同一分区才能保证有序 */
    private Long driverId;

    private double lng;

    private double lat;

    /** 司机上报时刻（epoch millis）。与入库时刻的差值就是队列延迟 */
    private long reportedAtMillis;
}
