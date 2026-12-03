package com.cityflow.trip.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

@Data
public class AcceptTripRequest {

    @NotNull(message = "司机ID不能为空")
    @Positive(message = "司机ID必须为正数")
    private Long driverId;
}
