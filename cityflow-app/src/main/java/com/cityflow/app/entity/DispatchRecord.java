package com.cityflow.app.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 派单尝试流水，对应 cf_trip.dispatch_record 表。
 *
 * <p>一单可多次派给不同司机，每次尝试一条记录。
 * 表上有 {@code uniq_trip_driver (trip_id, driver_id)}，
 * 保证同一单不会重复派给同一司机——这是防重派的第二道防线。
 *
 * <p>本表没有 deleted 字段：流水只增不改，不需要逻辑删除。
 */
@Data
@TableName("dispatch_record")
public class DispatchRecord {

    /** 主键，雪花 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 订单ID */
    private Long tripId;

    /** 被派单司机ID */
    private Long driverId;

    /** 第几次派单尝试，从 1 开始，与 trip.dispatch_attempt 同步 */
    private Integer attemptNo;

    /** 派单状态，取值见 DispatchStatus */
    private Integer status;

    /** 派单得分，当前阶段直接存司机服务分，阶段 3 会换成距离+服务分+空闲时长的加权 */
    private BigDecimal score;

    /** 司机到上车点直线距离（米），阶段 1 无位置数据，留空 */
    private Integer distanceM;

    /** 本次派单超时时间，到点未响应即视为 EXPIRED */
    private LocalDateTime expireAt;

    /** 司机响应时间 */
    private LocalDateTime respondedAt;

    /** 推送时间 */
    private LocalDateTime createdAt;
}
