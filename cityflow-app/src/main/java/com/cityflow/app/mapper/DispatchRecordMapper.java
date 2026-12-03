package com.cityflow.app.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.app.entity.DispatchRecord;
import org.apache.ibatis.annotations.Mapper;

/**
 * 派单流水 Mapper。
 *
 * <p>阶段 1 只用到按 tripId 查历史、按 tripId+driverId 精确查。
 * 阶段 5 做超时重派时会加「扫描 status=PUSHED 且 expire_at < now」的查询，
 * 那条查询必须走 idx_status_expire 索引，不能全表扫。
 */
@Mapper
public interface DispatchRecordMapper extends BaseMapper<DispatchRecord> {
}
