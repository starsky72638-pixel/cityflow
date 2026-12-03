package com.cityflow.driver.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityflow.driver.entity.DriverLocationTrack;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 轨迹表 Mapper。纯 append，单条用 BaseMapper.insert，批量用下面的 insertBatch。
 */
@Mapper
public interface DriverLocationTrackMapper extends BaseMapper<DriverLocationTrack> {

    /**
     * 批量插入。一条 SQL 插 N 行，把 N 次网络往返 + N 次事务提交压成 1 次。
     *
     * <p><b>为什么是 INSERT IGNORE 而不是普通 INSERT：</b>
     * 消费者改成批量提交后，一批失败会整批重放。轨迹表没有业务幂等键，
     * 重放就会插重复行。唯一索引 uniq_driver_time(driver_id, reported_at) 挡住重复，
     * IGNORE 让重复变成「跳过」而不是「整批报错」——一条重复不该拖垮 500 条。
     *
     * <p>代价：IGNORE 会把错误降级成警告（例如字段被截断也不报），
     * 所以这张表不能靠数据库报错发现数据问题，校验必须放在写入前。
     *
     * <p><b>为什么 id 要手动赋值：</b>自定义 SQL 不经过 MyBatis-Plus 的
     * {@code ASSIGN_ID} 自动填充，主键必须由调用方用 IdWorker 生成后传进来。
     */
    @Insert("<script>"
            + "INSERT IGNORE INTO driver_location_track (id, driver_id, lng, lat, reported_at) VALUES "
            + "<foreach collection='list' item='it' separator=','>"
            + "(#{it.id}, #{it.driverId}, #{it.lng}, #{it.lat}, #{it.reportedAt})"
            + "</foreach>"
            + "</script>")
    int insertBatch(@Param("list") List<DriverLocationTrack> list);
}
