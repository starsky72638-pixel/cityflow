package com.cityflow.driver.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 司机实体，对应 cf_driver.driver 表。
 *
 * <p>和阶段 1 的 com.cityflow.app.entity.Driver 是两个独立的类，不是同一个。
 * 这就是拆服务后必然出现的情况：同一份数据结构在两个进程里各有一份定义，
 * 靠接口契约保证一致，而不是靠共享一个 jar。
 *
 * <p>表里没有经纬度：司机实时位置在 Redis GEO（阶段 3），不在 MySQL。
 */
@Data
@TableName("driver")
public class Driver {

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

    /** 所属城市 */
    private Integer cityId;

    /** 0 离线 / 1 空闲 / 2 服务中 */
    private Integer status;

    /** 服务分 0.00 - 5.00，派单排序依据 */
    private BigDecimal serviceScore;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    @Version
    private Integer version;
}
