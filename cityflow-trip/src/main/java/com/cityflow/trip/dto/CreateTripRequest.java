package com.cityflow.trip.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 下单请求体。
 *
 * <p>不接收费用、距离：这些必须服务端算，让客户端传等于让乘客自己定价。
 */
@Data
public class CreateTripRequest {

    @NotNull(message = "乘客ID不能为空")
    @Positive(message = "乘客ID必须为正数")
    private Long passengerId;

    @NotNull(message = "城市ID不能为空")
    @Positive(message = "城市ID必须为正数")
    private Integer cityId;

    @NotNull(message = "上车点经度不能为空")
    @DecimalMin(value = "-180.0", message = "经度必须在 -180 到 180 之间")
    @DecimalMax(value = "180.0", message = "经度必须在 -180 到 180 之间")
    private BigDecimal originLng;

    @NotNull(message = "上车点纬度不能为空")
    @DecimalMin(value = "-90.0", message = "纬度必须在 -90 到 90 之间")
    @DecimalMax(value = "90.0", message = "纬度必须在 -90 到 90 之间")
    private BigDecimal originLat;

    @NotBlank(message = "上车点地址不能为空")
    @Size(max = 200, message = "上车点地址不能超过 200 字")
    private String originAddress;

    @NotNull(message = "目的地经度不能为空")
    @DecimalMin(value = "-180.0", message = "经度必须在 -180 到 180 之间")
    @DecimalMax(value = "180.0", message = "经度必须在 -180 到 180 之间")
    private BigDecimal destLng;

    @NotNull(message = "目的地纬度不能为空")
    @DecimalMin(value = "-90.0", message = "纬度必须在 -90 到 90 之间")
    @DecimalMax(value = "90.0", message = "纬度必须在 -90 到 90 之间")
    private BigDecimal destLat;

    @NotBlank(message = "目的地地址不能为空")
    @Size(max = 200, message = "目的地地址不能超过 200 字")
    private String destAddress;
}
