package com.cityflow.app.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 司机动作请求体，用于「到达上车点」「开始行程」这类只需要司机身份的接口。
 *
 * <p>只带 driverId：服务端会用它与订单上的 driver_id 比对，
 * 不匹配直接 403，防止别的司机替别人推进订单状态。
 */
@Data
public class DriverActionRequest {

    @NotNull(message = "司机ID不能为空")
    @Positive(message = "司机ID必须为正数")
    private Long driverId;
}
