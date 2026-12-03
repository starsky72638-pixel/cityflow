package com.cityflow.trip.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 派单尝试流水，对应 cf_trip.dispatch_record 表。
 */
@Data
@TableName("dispatch_record")
public class DispatchRecord {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tripId;

    private Long driverId;

    /** 第几次派单尝试，从 1 开始 */
    private Integer attemptNo;

    /** 0 已推送 / 1 已接单 / 2 已拒绝 / 3 已超时 / 4 已取消 */
    private Integer status;

    private BigDecimal score;

    private Integer distanceM;

    private LocalDateTime expireAt;

    private LocalDateTime respondedAt;

    private LocalDateTime createdAt;
}
