package com.cityflow.driver.service;

import com.cityflow.driver.dto.NearbyDriverVO;
import com.cityflow.driver.entity.Driver;
import com.cityflow.driver.exception.BizException;
import com.cityflow.driver.mapper.DriverMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 司机位置服务（Redis GEO）。
 *
 * <p>为什么必须用 Redis GEO 而不是 MySQL：
 * 「找出坐标点周围 3 公里内的所有司机」在 SQL 里的写法是
 * {@code WHERE 计算两点的球面距离 < 3000}，这个表达式无法走索引，
 * 只能全表扫描 + 逐行算三角函数。10 万司机时单次查询就要几百毫秒。
 *
 * <p>Redis GEO 把经纬度编码成一个 52 位的 geohash 存进有序集合（ZSet），
 * 查询时走 ZSet 的范围扫描，复杂度接近 O(log N)，3 公里查询在毫秒级。
 *
 * <p>这就是「因为数据特征必须换存储」的典型场景——不是因为 Redis 时髦，
 * 而是因为 SQL 在这个查询上根本没有可用索引。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverGeoService {

    /**
     * key 按城市分开：cf:driver:geo:1
     *
     * <p>不分城市的话，全国司机会挤在一个 ZSet 里，
     * 而派单永远只查同城，分城市能让每个 key 保持小体积、范围扫描更快。
     */
    private static final String GEO_KEY_PREFIX = "cf:driver:geo:";

    private final StringRedisTemplate redisTemplate;
    private final DriverMapper driverMapper;

    /**
     * 上报位置：GEOADD key lng lat member
     *
     * <p>同一个 member 重复 GEOADD 是覆盖，天然幂等——司机不停上报同一位置也不会出错。
     * 这也是它适合做心跳的原因。
     */
    public void reportLocation(Long driverId, BigDecimal lng, BigDecimal lat) {

        Driver driver = driverMapper.selectById(driverId);
        if (driver == null) {
            throw new BizException(404, "司机不存在: " + driverId);
        }

        String key = GEO_KEY_PREFIX + driver.getCityId();

        redisTemplate.opsForGeo().add(
                key,
                new Point(lng.doubleValue(), lat.doubleValue()),
                String.valueOf(driverId));

        log.debug("位置上报 driverId={}, cityId={}, lng={}, lat={}",
                driverId, driver.getCityId(), lng, lat);
    }

    /**
     * 查附近司机：GEOSEARCH key FROMLONLAT lng lat BYRADIUS radius m ASC WITHDIST
     *
     * <p>返回结果已按距离升序，且每条带距离值——距离由 Redis 算，应用不再算一遍。
     *
     * <p>注意这里【只返回 GEO 里有的司机】。没上报过位置的司机查不到，
     * 业务上合理：不知道司机在哪，就没法派单。
     */
    public List<NearbyDriverVO> findNearby(Integer cityId, double lng, double lat,
                                           int radiusM, int limit) {

        String key = GEO_KEY_PREFIX + cityId;

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().radius(
                        key,
                        // Spring Data Redis 的 Metrics 枚举里没有 METERS，
                        // 只有 KILOMETERS / MILES / NEUTRAL。半径统一按公里传，
                        // 3000 米 → 3.0 公里，精度足够（距离只用于排序和夹逼，不做精确计算）。
                        new Circle(new Point(lng, lat),
                                new Distance(radiusM / 1000.0, Metrics.KILOMETERS)),
                        RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                                .includeDistance()
                                .sortAscending()
                                .limit(limit));

        if (results == null || results.getContent().isEmpty()) {
            log.debug("附近无司机 cityId={}, lng={}, lat={}, radius={}m", cityId, lng, lat, radiusM);
            return List.of();
        }

        List<Long> ids = results.getContent().stream()
                .map(r -> parseDriverId(r.getContent().getName()))
                .filter(id -> id != null)
                .toList();

        // 批量查档案，避免 N+1 查询
        Map<Long, Driver> driverMap = driverMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Driver::getId, Function.identity()));

        List<NearbyDriverVO> list = new ArrayList<>();
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> r : results) {
            Long id = parseDriverId(r.getContent().getName());
            if (id == null) {
                continue;
            }
            Driver d = driverMap.get(id);
            if (d == null) {
                // GEO 里有、库里没有：司机被删了但位置没清。属于脏数据，跳过并记日志
                log.warn("GEO 中的司机在数据库不存在，忽略 driverId={}", id);
                continue;
            }
            // 单位换算不能省：查询时半径传的是 KILOMETERS，Redis 返回的距离也是公里，
            // 直接塞进 distanceM（米）会差 1000 倍——0.41 公里的司机会被记成 0.41 米。
            // 显式 in(KILOMETERS) 保证不管将来查询单位怎么改，这里拿到的都是公里。
            double distanceM = r.getDistance().in(Metrics.KILOMETERS).getValue() * 1000;

            list.add(new NearbyDriverVO(d.getId(), d.getName(), d.getPlateNo(), d.getCarModel(),
                    d.getServiceScore(), d.getStatus(), distanceM));
        }

        return list;
    }

    /**
     * 批量写 GEO：同一城市一次 GEOADD 写多个 member。
     *
     * <p>单条版每条消息一次 GEOADD，一次网络往返约 0.2~0.5ms；
     * 批量版 500 条压成 1 次命令，这部分开销直接降两个数量级。
     *
     * <p>同一司机在一批里出现多次时，Map 会覆盖，最终只写最后一个位置——
     * 这正是想要的：GEO 只存最新位置，中间那几次没有意义。
     *
     * @param lngLatByDriver driverId -> [lng, lat]
     */
    public void addBatch(Integer cityId, java.util.Map<Long, double[]> lngLatByDriver) {
        if (lngLatByDriver == null || lngLatByDriver.isEmpty()) {
            return;
        }
        String key = GEO_KEY_PREFIX + cityId;
        java.util.Map<String, Point> points = new java.util.LinkedHashMap<>();
        lngLatByDriver.forEach((driverId, lngLat) ->
                points.put(String.valueOf(driverId), new Point(lngLat[0], lngLat[1])));

        redisTemplate.opsForGeo().add(key, points);

        log.debug("批量位置写入 cityId={}, 条数={}", cityId, points.size());
    }

    /** 司机下线/删除时清掉位置，避免脏数据被召回 */
    public void removeLocation(Integer cityId, Long driverId) {
        redisTemplate.opsForGeo().remove(GEO_KEY_PREFIX + cityId, String.valueOf(driverId));
    }

    private Long parseDriverId(String raw) {
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException e) {
            log.warn("GEO member 不是合法司机ID: {}", raw);
            return null;
        }
    }
}
