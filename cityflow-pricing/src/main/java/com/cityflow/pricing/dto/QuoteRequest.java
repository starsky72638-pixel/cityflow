package com.cityflow.pricing.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 算钱请求。
 *
 * <p>只接收三个原始事实：哪个城市、跑了多远、跑了多久。
 * 不接收任何金额——钱是算出来的，不是传进来的。
 */
@Data
public class QuoteRequest {

    @NotNull(message = "城市ID不能为空")
    @Positive(message = "城市ID必须为正数")
    private Integer cityId;

    @NotNull(message = "行驶距离不能为空")
    @Min(value = 0, message = "行驶距离不能为负数")
    @Max(value = 500_000, message = "行驶距离超过 500 公里，疑似异常数据")
    private Integer distanceM;

    @NotNull(message = "行驶时长不能为空")
    @Min(value = 0, message = "行驶时长不能为负数")
    @Max(value = 43_200, message = "行驶时长超过 12 小时，疑似异常数据")
    private Integer durationS;
}
