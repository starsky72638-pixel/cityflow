package com.cityflow.app.entity;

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
 * <p>状态字段 {@link #status} 存的是 TINYINT，取值由
 * {@link com.cityflow.app.enums.TripStatus} 定义，禁止在代码里直接写魔法数字。
 *
 * <p>注意两点容易踩的：
 * <ol>
 *   <li>{@link #activeDriverId} 是防重复接单的数据库兜底，接单时写入、取消/完成时清空。
 *       业务代码不要随意改它，改错了会让唯一索引失效或误伤其他订单。</li>
 *   <li>{@link #version} 配了 @Version，但必须注册
 *       OptimisticLockerInnerInterceptor 才生效，见 MybatisPlusConfig。</li>
 * </ol>
 */
@Data
@TableName("trip")
public class Trip {

    /** 订单ID，雪花算法。创建时由代码显式生成，因为单号要拼它 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 业务单号：T + yyyyMMdd + 雪花ID，全局唯一且可读 */
    private String tripNo;

    /** 乘客ID */
    private Long passengerId;

    /** 接单司机ID，未接单为 null */
    private Long driverId;

    /** 防重复接单：接单时 = driverId，取消/完成置 null。配唯一索引 uniq_active_driver */
    private Long activeDriverId;

    /** 城市ID */
    private Integer cityId;

    /** 订单状态，取值见 TripStatus，库中 TINYINT */
    private Integer status;

    /** 上车点经度 */
    private BigDecimal originLng;

    /** 上车点纬度 */
    private BigDecimal originLat;

    /** 上车点地址 */
    private String originAddress;

    /** 目的地经度 */
    private BigDecimal destLng;

    /** 目的地纬度 */
    private BigDecimal destLat;

    /** 目的地地址 */
    private String destAddress;

    /** 预估距离（米） */
    private Integer estimatedDistanceM;

    /** 预估时长（秒） */
    private Integer estimatedDurationS;

    /** 预估费用，下单时锁定快照 */
    private BigDecimal estimatedFare;

    /** 实际距离（米），行程结束时写入 */
    private Integer actualDistanceM;

    /** 实际时长（秒） */
    private Integer actualDurationS;

    /** 实际费用，支付依据 */
    private BigDecimal actualFare;

    /** 已派单次数 */
    private Integer dispatchAttempt;

    /** 取消方：1 乘客 / 2 司机 / 3 系统超时 */
    private Integer cancelBy;

    /** 取消原因 */
    private String cancelReason;

    /** 接单时间 */
    private LocalDateTime acceptedAt;

    /** 上车时间 */
    private LocalDateTime startedAt;

    /** 到达目的地时间 */
    private LocalDateTime finishedAt;

    /** 支付完成时间 */
    private LocalDateTime paidAt;

    /** 创建时间，由数据库 DEFAULT CURRENT_TIMESTAMP(3) 填充 */
    private LocalDateTime createdAt;

    /** 更新时间，由数据库 ON UPDATE 自动维护 */
    private LocalDateTime updatedAt;

    /** 逻辑删除 0 正常 / 1 删除 */
    @TableLogic
    private Integer deleted;

    /** 乐观锁版本号，每次 update 自增 */
    @Version
    private Integer version;
}
