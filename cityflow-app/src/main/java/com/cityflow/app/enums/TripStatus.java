package com.cityflow.app.enums;

import lombok.Getter;

import java.util.Map;
import java.util.Set;

/**
 * 订单状态 + 合法转移白名单 —— 整个状态机的本体。
 *
 * <p>设计要点：状态转移不是散落在 Service 里的 if-else，而是集中在这里的一张表。
 * 任何业务代码想把订单从 A 改成 B，都必须先问 {@link #canTransitionTo(TripStatus)}，
 * 不在白名单里的转移一律拒绝。这样"订单为什么会变成这个状态"永远只有一个答案。
 *
 * <p>白名单之外没有任何合法路径，也就是说：
 * <ul>
 *   <li>已支付 / 已取消 是终态，出不去（isTerminal 为 true）</li>
 *   <li>不能从「待派单」直接跳到「行程中」，必须逐级流转</li>
 *   <li>行程中不能取消（阶段 1 简化，现实中取消要结算，留到阶段 5）</li>
 * </ul>
 *
 * <p>code 与数据库 trip.status 的 TINYINT 值一一对应，禁止改数字，
 * 改了会导致历史数据全部错位。
 */
@Getter
public enum TripStatus {

    /** 乘客已下单，尚未发起派单 */
    PENDING(0, "待派单"),

    /** 已推送派单，等待司机响应 */
    DISPATCHING(1, "派单中"),

    /** 司机已接单，正在前往上车点 */
    ACCEPTED(2, "已接单"),

    /** 司机已到达上车点，等待乘客上车 */
    ARRIVED(3, "已到达"),

    /** 乘客已上车，行程进行中 */
    IN_TRIP(4, "行程中"),

    /** 已到达目的地，账单已生成，待支付 */
    COMPLETED(5, "已完成"),

    /** 支付完成，终态 */
    PAID(6, "已支付"),

    /** 已取消，终态 */
    CANCELLED(7, "已取消");

    private final int code;
    private final String desc;

    TripStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    /**
     * 合法转移表：key 是当前状态，value 是允许转到的状态集合。
     * 没有列出的转移 = 非法，业务代码必须拒绝。
     *
     * <p>注意 Map.of 最多支持 10 个键值对，当前 8 个，以后加状态会超限，
     * 届时要改成 Map.ofEntries 或静态块。
     */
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

    /** 当前状态能否转到目标状态。终态恒为 false。 */
    public boolean canTransitionTo(TripStatus target) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(target);
    }

    /** 是否终态（没有任何出边）。支付和取消之后不允许再变。 */
    public boolean isTerminal() {
        return ALLOWED.getOrDefault(this, Set.of()).isEmpty();
    }

    /**
     * 按数据库里的 TINYINT 值反查枚举。
     *
     * <p>查不到抛 IllegalArgumentException 而不是业务异常：
     * 这说明库里存了脏数据或枚举被改过，是程序 bug，不是用户操作错误，
     * 不应该被 GlobalExceptionHandler 当成 400 返回给前端。
     */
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
