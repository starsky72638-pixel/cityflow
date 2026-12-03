package com.cityflow.app.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 司机实体，对应 cf_trip.driver 表。
 *
 * <p>字段名与表字段的对应关系靠 MyBatis-Plus 的驼峰映射自动完成：
 * 表里的 plate_no / car_model / city_id / service_score / created_at
 * 自动映射到 plateNo / carModel / cityId / serviceScore / createdAt，
 * 不需要在字段上写 @TableField 逐个声明。
 *
 * <p>注意：本类没有「经纬度」字段。司机实时位置不进 MySQL，阶段 3 放 Redis GEO。
 *
 * <p>阶段 2 拆服务时，本类整体迁移到 driver-service 的 com.cityflow.driver.entity 包下，
 * 表也从 cf_trip.driver 迁到 cf_driver.driver，表结构不变。
 */
@Data
@TableName("driver")
public class Driver {

    /** 主键，雪花算法。ASSIGN_ID = 插入时由 MyBatis-Plus 生成，不用数据库自增 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 姓名 */
    private String name;

    /** 手机号 */
    private String phone;

    /** 车牌号 */
    private String plateNo;

    /** 车型 */
    private String carModel;

    /** 所属城市 ID */
    private Integer cityId;

    /** 业务状态：0 离线 / 1 空闲 / 2 服务中。注意"此刻是否在线"的权威值在 Redis Bitmap，不查这列 */
    private Integer status;

    /** 服务分 0.00 - 5.00，派单权重之一 */
    private BigDecimal serviceScore;

    /** 创建时间，由数据库 DEFAULT CURRENT_TIMESTAMP(3) 填充，Java 侧不赋值 */
    private LocalDateTime createdAt;

    /** 更新时间，由数据库 ON UPDATE 自动维护 */
    private LocalDateTime updatedAt;

    /**
     * 逻辑删除：0 正常 / 1 删除。
     * 加了 @TableLogic 后，所有经 MyBatis-Plus 生成的查询会自动追加 where deleted = 0，
     * delete 语句会自动变成 update ... set deleted = 1。
     * 这一条在启动后的 SQL 日志里能直接看到，是验证项之一。
     */
    @TableLogic
    private Integer deleted;

    /**
     * 乐观锁版本号。
     * 现在只读不写，@Version 注解等阶段 1 写下单接口、注册
     * OptimisticLockerInnerInterceptor 时再加，否则加了也不生效（会静默失效）。
     */
    private Integer version;
}
