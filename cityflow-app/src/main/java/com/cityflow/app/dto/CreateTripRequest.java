package com.cityflow.app.dto;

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
 * <p>校验分两类，缺一不可：
 * <ul>
 *   <li>{@link NotNull} / {@link NotBlank}：必填，缺了直接 400，不进业务逻辑</li>
 *   <li>{@code @DecimalMin/@DecimalMax}：经纬度范围。这层校验不是形式主义——
 *       经度超出 ±180、纬度超出 ±90 的数据一旦进库，后面做距离计算会算出 NaN，
 *       而且是在派单时才发现，排查成本极高</li>
 * </ul>
 *
 * <p>地址限长 200 与数据库 VARCHAR(200) 对齐，防止插入时被 MySQL 截断或报错。
 * 阶段 1 不接收预估费用、距离等字段：这些应由服务端计算，不能让客户端传，
 * 否则乘客可以把 estimatedFare 改成 0.01。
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
