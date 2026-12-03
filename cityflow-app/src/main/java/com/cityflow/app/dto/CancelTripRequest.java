package com.cityflow.app.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 取消订单请求体。
 *
 * <p>cancelBy 必须由调用方明确给出（1 乘客 / 2 司机），不能用默认值：
 * 取消率是司机考核指标，谁取消的必须记清楚，否则没法追责也没法做风控。
 */
@Data
public class CancelTripRequest {

    @NotNull(message = "取消方不能为空")
    @Min(value = 1, message = "取消方只能是 1乘客 或 2司机")
    @Max(value = 2, message = "取消方只能是 1乘客 或 2司机")
    private Integer cancelBy;

    @Size(max = 200, message = "取消原因不能超过 200 字")
    private String reason;
}
