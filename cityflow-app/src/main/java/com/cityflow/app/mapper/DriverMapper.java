package com.cityflow.app.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.app.entity.Driver;
import org.apache.ibatis.annotations.Mapper;

/**
 * 司机 Mapper。
 *
 * <p>继承 BaseMapper&lt;Driver&gt; 后即获得 selectList / selectById / selectCount /
 * insert / updateById / deleteById 等方法，本阶段【不写一行 SQL、不建 XML】。
 *
 * <p>为什么既写 @Mapper 又要在启动类写 @MapperScan？
 * <ul>
 *   <li>@MapperScan 是真正让 Spring 扫描并注册 Bean 的，缺了它启动会报
 *       No qualifying bean of type 'DriverMapper'</li>
 *   <li>@Mapper 让 IDEA 能识别这是一个 MyBatis 接口（否则编辑器里注入处会报红波浪线）</li>
 * </ul>
 * 两个都写，编译期和运行期都不出错。
 */
@Mapper
public interface DriverMapper extends BaseMapper<Driver> {
}
