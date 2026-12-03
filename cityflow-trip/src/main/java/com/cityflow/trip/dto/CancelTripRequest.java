package com.cityflow.trip.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CancelTripRequest {

    @NotNull(message = "取消方不能为空")
    @Min(value = 1, message = "取消方只能是 1乘客 或 2司机")
    @Max(value = 2, message = "取消方只能是 1乘客 或 2司机")
    private Integer cancelBy;

    @Size(max = 200, message = "取消原因不能超过 200 字")
    private String reason;
}
