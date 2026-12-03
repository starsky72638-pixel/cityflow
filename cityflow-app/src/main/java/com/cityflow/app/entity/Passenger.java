package com.cityflow.app.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 乘客实体（阶段 1 简版），对应 cf_trip.passenger 表。
 *
 * <p>阶段 1 只需要它能按 ID 查出来做存在性校验，实名信息、常用地址等
 * 阶段 2 迁移到 cf_user 后再补。
 */
@Data
@TableName("passenger")
public class Passenger {

    /** 乘客ID，雪花 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 昵称 */
    private String name;

    /** 手机号 */
    private String phone;

    /** 常用城市 */
    private Integer cityId;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;

    /** 逻辑删除 0 正常 / 1 删除 */
    @TableLogic
    private Integer deleted;

    /** 乐观锁版本号 */
    private Integer version;
}
