package com.cityflow.app.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.app.entity.TripStatusLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 状态流水 Mapper。阶段 1 只做 insert 和按 tripId 查询。
 */
@Mapper
public interface TripStatusLogMapper extends BaseMapper<TripStatusLog> {
}
