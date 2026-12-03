package com.cityflow.app.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单状态变更流水，对应 cf_trip.trip_status_log 表。
 *
 * <p>只增不改、不删。排查"这单为什么卡住了"全靠它：
 * 每条记录说明「谁、在什么时间、把订单从哪个状态推到了哪个状态」。
 *
 * <p>注意本表没有 deleted 字段，也没有 version —— 流水不需要逻辑删除和乐观锁。
 */
@Data
@TableName("trip_status_log")
public class TripStatusLog {

    /** 主键，雪花 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 订单ID */
    private Long tripId;

    /** 变更前状态，见 TripStatus */
    private Integer fromStatus;

    /** 变更后状态 */
    private Integer toStatus;

    /** 操作方：1 乘客 / 2 司机 / 3 系统 */
    private Integer operatorType;

    /** 操作方ID，系统操作为 null */
    private Long operatorId;

    /** 备注 / 取消原因 */
    private String remark;

    /** 发生时间，数据库默认值填充 */
    private LocalDateTime createdAt;
}
