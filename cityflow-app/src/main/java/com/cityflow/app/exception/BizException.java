package com.cityflow.app.exception;

import lombok.Getter;

/**
 * 业务异常。
 *
 * <p>和普通 RuntimeException 的区别：它表示"用户操作不合法"，
 * 是预期内的分支（乘客不存在、订单状态不对、司机已被抢），
 * 由 GlobalExceptionHandler 转成 4xx 返回，且不打印完整堆栈。
 *
 * <p>程序 bug（空指针、状态码非法）仍然抛普通异常，走 500 + 完整堆栈，
 * 两者不能混为一谈，否则线上全是 500 没法区分是谁的问题。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(String message) {
        this(400, message);
    }

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }
}
