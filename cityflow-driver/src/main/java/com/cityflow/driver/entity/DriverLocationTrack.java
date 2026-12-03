package com.cityflow.driver.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 司机轨迹存档，对应 cf_driver.driver_location_track 表。
 *
 * <p>刻意没有 deleted / version 字段：轨迹是不可变事实，只 append 不修改，
 * 不需要逻辑删除也不需要乐观锁。少两个字段，插入时少两次判断。
 *
 * <p>created_at 不在这里赋值，交给数据库 DEFAULT CURRENT_TIMESTAMP(3)。
 * MyBatis-Plus 默认只插入非空字段，字段为 null 时会被省略，DB 默认值自动生效。
 */
@Data
@TableName("driver_location_track")
public class DriverLocationTrack {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long driverId;

    private BigDecimal lng;

    private BigDecimal lat;

    /** 司机上报时刻 */
    private LocalDateTime reportedAt;
}
