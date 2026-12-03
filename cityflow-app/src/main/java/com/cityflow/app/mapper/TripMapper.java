package com.cityflow.app.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.app.entity.Trip;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单 Mapper。
 *
 * <p>本阶段只用 BaseMapper 提供的通用方法，还没有手写 SQL。
 * 阶段 1 后期会出现「按城市+状态+超时时间扫描待重派订单」这类查询，
 * 到时候再加 @Select 或 XML。
 */
@Mapper
public interface TripMapper extends BaseMapper<Trip> {
}
