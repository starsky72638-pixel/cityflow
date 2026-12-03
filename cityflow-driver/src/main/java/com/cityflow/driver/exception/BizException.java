package com.cityflow.driver.exception;

import lombok.Getter;

/**
 * 业务异常。
 *
 * <p>阶段 2 先每个服务各有一份，等模块多起来（3 个以上）再抽 cityflow-common 统一。
 * 过早抽公共 jar 会让服务之间重新耦合——改一个类要重新发布所有服务。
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
