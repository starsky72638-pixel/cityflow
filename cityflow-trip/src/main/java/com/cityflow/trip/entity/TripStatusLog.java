package com.cityflow.trip.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单状态变更流水，对应 cf_trip.trip_status_log 表。只增不改。
 */
@Data
@TableName("trip_status_log")
public class TripStatusLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tripId;

    private Integer fromStatus;

    private Integer toStatus;

    /** 1 乘客 / 2 司机 / 3 系统 */
    private Integer operatorType;

    private Long operatorId;

    private String remark;

    private LocalDateTime createdAt;
}
