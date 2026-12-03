package com.cityflow.app.enums;

import lombok.Getter;

/**
 * 派单记录状态，对应 dispatch_record.status。
 *
 * <p>和订单状态不同：订单状态描述「这一单到哪一步了」，
 * 派单状态描述「这一次派给这个司机的推送，结果如何」。
 * 一单可以有多条派单记录，每条各自有状态。
 */
@Getter
public enum DispatchStatus {

    /** 已推送给司机，等待响应 */
    PUSHED(0, "已推送"),

    /** 司机接单 */
    ACCEPTED(1, "已接单"),

    /** 司机拒绝 */
    REJECTED(2, "已拒绝"),

    /** 超过 expire_at 未响应 */
    EXPIRED(3, "已超时"),

    /** 订单在司机响应前被取消 */
    CANCELLED(4, "已取消");

    private final int code;
    private final String desc;

    DispatchStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static DispatchStatus of(Integer code) {
        if (code != null) {
            for (DispatchStatus s : values()) {
                if (s.code == code) {
                    return s;
                }
            }
        }
        throw new IllegalArgumentException("非法的派单状态码: " + code);
    }
}
