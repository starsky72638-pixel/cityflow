package com.cityflow.app.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 结束行程请求体。
 *
 * <p>distanceM / durationS 由司机端上报。这里刻意【不接受】费用：
 * 钱必须服务端算，客户端传什么就收什么，等于让乘客自己定价。
 * 阶段 2 这两个值也会改成由位置轨迹算出来，不再信客户端上报。
 */
@Data
public class FinishTripRequest {

    @NotNull(message = "司机ID不能为空")
    @Positive(message = "司机ID必须为正数")
    private Long driverId;

    /** 实际行驶距离（米），0 ~ 500 公里 */
    @NotNull(message = "行驶距离不能为空")
    @Min(value = 0, message = "行驶距离不能为负数")
    @Max(value = 500_000, message = "行驶距离超过 500 公里，疑似异常数据")
    private Integer distanceM;

    /** 实际行驶时长（秒），0 ~ 12 小时 */
    @NotNull(message = "行驶时长不能为空")
    @Min(value = 0, message = "行驶时长不能为负数")
    @Max(value = 43_200, message = "行驶时长超过 12 小时，疑似异常数据")
    private Integer durationS;
}
