package com.cityflow.trip.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 行程订单实体，对应 cf_trip.trip 表。
 *
 * <p>和阶段 1 的 com.cityflow.app.entity.Trip 结构一致，包名不同。
 * 阶段 2 是「搬迁」，不是重写——业务规则一行不改，只换运行位置。
 */
@Data
@TableName("trip")
public class Trip {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String tripNo;

    private Long passengerId;

    /** 接单司机ID */
    private Long driverId;

    /**
     * 防重复接单：接单时 = driverId，取消/行程结束时置 null。
     * 配唯一索引 uniq_active_driver，「一个司机同时只能有一张进行中订单」由数据库保证。
     *
     * <p>注意：拆服务后这个字段仍然在 trip 库里，因为约束是「订单维度的」，
     * 不属于司机服务。司机服务只提供候选列表，不管占用关系。
     */
    private Long activeDriverId;

    private Integer cityId;

    private Integer status;

    private BigDecimal originLng;

    private BigDecimal originLat;

    private String originAddress;

    private BigDecimal destLng;

    private BigDecimal destLat;

    private String destAddress;

    private Integer estimatedDistanceM;

    private Integer estimatedDurationS;

    private BigDecimal estimatedFare;

    private Integer actualDistanceM;

    private Integer actualDurationS;

    private BigDecimal actualFare;

    private Integer dispatchAttempt;

    private Integer cancelBy;

    private String cancelReason;

    private LocalDateTime acceptedAt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private LocalDateTime paidAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    @Version
    private Integer version;
}
