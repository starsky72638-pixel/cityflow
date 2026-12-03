package com.cityflow.driver.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.driver.entity.Driver;
import org.apache.ibatis.annotations.Mapper;

/**
 * 司机 Mapper。零 SQL、零 XML，全靠 BaseMapper。
 */
@Mapper
public interface DriverMapper extends BaseMapper<Driver> {
}
