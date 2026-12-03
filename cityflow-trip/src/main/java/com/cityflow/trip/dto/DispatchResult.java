package com.cityflow.trip.dto;

/**
 * 派单结果。
 */
public record DispatchResult(
        Long tripId,
        Long driverId,
        Long dispatchRecordId,
        int attemptNo,
        String expireAt
) {
}
