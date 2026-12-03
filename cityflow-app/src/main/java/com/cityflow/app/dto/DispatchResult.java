package com.cityflow.app.dto;

/**
 * 派单结果，只返回调用方需要的字段。
 *
 * <p>用 record 而不是完整实体：派单接口不需要把整个 DispatchRecord 回给前端，
 * 暴露越少越不容易被误用。阶段 2 拆服务后这个结构可以直接当 RPC 返回体。
 */
public record DispatchResult(
        Long tripId,
        Long driverId,
        Long dispatchRecordId,
        int attemptNo,
        String expireAt
) {
}
