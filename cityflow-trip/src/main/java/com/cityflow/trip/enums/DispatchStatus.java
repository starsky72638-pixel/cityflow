package com.cityflow.trip.enums;

import lombok.Getter;

/**
 * 派单记录状态，对应 dispatch_record.status。
 */
@Getter
public enum DispatchStatus {

    PUSHED(0, "已推送"),
    ACCEPTED(1, "已接单"),
    REJECTED(2, "已拒绝"),
    EXPIRED(3, "已超时"),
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
