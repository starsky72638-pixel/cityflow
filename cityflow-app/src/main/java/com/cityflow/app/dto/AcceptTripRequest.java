package com.cityflow.app.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 接单请求体。只带 driverId —— 订单 ID 在 URL 上，不用重复传。
 */
@Data
public class AcceptTripRequest {

    @NotNull(message = "司机ID不能为空")
    @Positive(message = "司机ID必须为正数")
    private Long driverId;
}
