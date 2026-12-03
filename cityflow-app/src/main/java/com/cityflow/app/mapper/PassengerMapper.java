package com.cityflow.app.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.app.entity.Passenger;
import org.apache.ibatis.annotations.Mapper;

/**
 * 乘客 Mapper。阶段 1 只用于下单时校验乘客是否存在。
 */
@Mapper
public interface PassengerMapper extends BaseMapper<Passenger> {
}
