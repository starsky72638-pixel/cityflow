package com.cityflow.trip.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 结束行程请求体。
 *
 * <p>不接受费用字段：钱必须服务端算。
 */
@Data
public class FinishTripRequest {

    @NotNull(message = "司机ID不能为空")
    @Positive(message = "司机ID必须为正数")
    private Long driverId;

    @NotNull(message = "行驶距离不能为空")
    @Min(value = 0, message = "行驶距离不能为负数")
    @Max(value = 500_000, message = "行驶距离超过 500 公里，疑似异常数据")
    private Integer distanceM;

    @NotNull(message = "行驶时长不能为空")
    @Min(value = 0, message = "行驶时长不能为负数")
    @Max(value = 43_200, message = "行驶时长超过 12 小时，疑似异常数据")
    private Integer durationS;
}
