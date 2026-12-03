package com.cityflow.trip.enums;

import lombok.Getter;

import java.util.Map;
import java.util.Set;

/**
 * 订单状态 + 合法转移白名单 —— 状态机的本体，和阶段 1 完全一致。
 *
 * <p>拆服务不影响这条规则的正确性：状态机是业务规则，不是部署形态。
 * 变的只是「状态变更发生后要不要发事件通知别人」（阶段 4 才做）。
 */
@Getter
public enum TripStatus {

    PENDING(0, "待派单"),
    DISPATCHING(1, "派单中"),
    ACCEPTED(2, "已接单"),
    ARRIVED(3, "已到达"),
    IN_TRIP(4, "行程中"),
    COMPLETED(5, "已完成"),
    PAID(6, "已支付"),
    CANCELLED(7, "已取消");

    private final int code;
    private final String desc;

    TripStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    private static final Map<TripStatus, Set<TripStatus>> ALLOWED = Map.of(
            PENDING,     Set.of(DISPATCHING, CANCELLED),
            DISPATCHING, Set.of(ACCEPTED, CANCELLED),
            ACCEPTED,    Set.of(ARRIVED, CANCELLED),
            ARRIVED,     Set.of(IN_TRIP, CANCELLED),
            IN_TRIP,     Set.of(COMPLETED),
            COMPLETED,   Set.of(PAID),
            PAID,        Set.of(),
            CANCELLED,   Set.of()
    );

    public boolean canTransitionTo(TripStatus target) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.getOrDefault(this, Set.of()).isEmpty();
    }

    public static TripStatus of(Integer code) {
        if (code != null) {
            for (TripStatus s : values()) {
                if (s.code == code) {
                    return s;
                }
            }
        }
        throw new IllegalArgumentException("非法的订单状态码: " + code);
    }
}
