package com.cityflow.trip.event;

import java.time.LocalDateTime;

/**
 * 订单事件消息体 —— 发到 Kafka 的 trip-event topic。
 *
 * <p>用 record 而不是 class：事件是**不可变的数据快照**，发出去之后就不该再改。
 * 普通 class 带 setter 会让人忍不住修改它，而修改已发事件毫无意义——
 * 真正发生的变更应该是一条新事件。
 *
 * <p>字段设计原则：**带上消费方需要的一切，不要求它回调查询**。
 * 如果消费方拿到 tripId 还要反过来调 trip 服务查详情，
 * 那异步解耦就白做了——依赖又回来了，而且把一个原本无关的服务拖进了故障域。
 */
public record TripEventPayload(

        /** 全局唯一事件ID，消费端幂等去重用。同一条事件重复投递时靠它识别 */
        String eventId,

        /** 事件类型，如 trip.dispatching / trip.accepted / trip.completed */
        String eventType,

        /** 订单ID */
        Long tripId,

        /** 业务单号，方便按单号排查，消费端不用再查 */
        String tripNo,

        Long passengerId,

        /** 接单司机ID，未接单时为 null */
        Long driverId,

        Integer cityId,

        /** 变更前状态 */
        Integer fromStatus,

        /** 变更后状态 */
        Integer toStatus,

        /** 操作方 1乘客 2司机 3系统 */
        Integer operatorType,

        Long operatorId,

        /** 发生时间，ISO-8601 字符串。不用 LocalDateTime 直接传——跨语言消费方解析不了 Java 类型 */
        String occurredAt,

        /** 冗余的关键业务数据，避免消费方反查 */
        String originAddress,

        String destAddress
) {

    public static TripEventPayload of(String eventId, String eventType, Long tripId, String tripNo,
                                      Long passengerId, Long driverId, Integer cityId,
                                      Integer fromStatus, Integer toStatus,
                                      Integer operatorType, Long operatorId,
                                      String originAddress, String destAddress) {
        return new TripEventPayload(eventId, eventType, tripId, tripNo, passengerId, driverId,
                cityId, fromStatus, toStatus, operatorType, operatorId,
                LocalDateTime.now().toString(), originAddress, destAddress);
    }
}
