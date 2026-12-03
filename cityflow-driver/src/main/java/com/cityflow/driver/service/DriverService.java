package com.cityflow.driver.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cityflow.driver.dto.DriverCandidateVO;
import com.cityflow.driver.dto.NearbyDriverVO;
import com.cityflow.driver.entity.Driver;
import com.cityflow.driver.exception.BizException;
import com.cityflow.driver.mapper.DriverMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 司机服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverService {

    /** 司机空闲，对应 driver.status = 1 */
    private static final int DRIVER_IDLE = 1;

    private static final int DEFAULT_CANDIDATE_LIMIT = 10;
    private static final int MAX_CANDIDATE_LIMIT = 50;

    /** 附近召回半径，3 公里 */
    private static final int NEARBY_RADIUS_M = 3000;

    /**
     * GEO 召回时多取几倍的量。
     * GEO 里的司机可能状态是「服务中」或在排除列表里，需要留出过滤余量，
     * 否则取 1 个、过滤掉 1 个就变成「无可用司机」。
     */
    private static final int GEO_OVER_FETCH_FACTOR = 3;

    private final DriverMapper driverMapper;
    private final DriverGeoService driverGeoService;

    /** 司机列表，online=true 只返回空闲司机 */
    public List<Driver> list(Boolean online) {
        return driverMapper.selectList(
                Wrappers.<Driver>lambdaQuery()
                        .eq(Boolean.TRUE.equals(online), Driver::getStatus, DRIVER_IDLE)
                        .orderByAsc(Driver::getId));
    }

    public Driver getById(Long id) {
        Driver driver = driverMapper.selectById(id);
        if (driver == null) {
            throw new BizException(404, "司机不存在: " + id);
        }
        return driver;
    }

    /**
     * 候选司机召回 —— trip 服务派单时通过 Feign 调这个。
     *
     * <p><b>两种模式，靠是否传坐标切换</b>：
     * <ul>
     *   <li><b>传了 lng/lat</b>：走 Redis GEO，返回 3 公里内按距离升序的司机。
     *       这是真实业务的做法——派单要派最近的，不是服务分最高的。</li>
     *   <li><b>没传坐标</b>：走原来的 SQL，返回全城空闲司机按服务分降序。
     *       保留这条路径是为了兼容旧调用方，也方便对照两种召回方式的差异。</li>
     * </ul>
     *
     * <p>GEO 模式只返回【上报过位置】的司机。没上报的查不到，
     * 业务上合理：不知道司机在哪，就没法判断他离乘客多远。
     */
    public List<DriverCandidateVO> findCandidates(Integer cityId, BigDecimal lng, BigDecimal lat,
                                                  String excludeIds, int limit) {

        List<Long> excluded = parseIds(excludeIds);

        int safeLimit = limit <= 0 ? DEFAULT_CANDIDATE_LIMIT : Math.min(limit, MAX_CANDIDATE_LIMIT);

        if (lng != null && lat != null) {
            return findByGeo(cityId, lng.doubleValue(), lat.doubleValue(), excluded, safeLimit);
        }

        return findByServiceScore(cityId, excluded, safeLimit);
    }

    /** GEO 模式：3 公里内、按距离升序 */
    private List<DriverCandidateVO> findByGeo(Integer cityId, double lng, double lat,
                                              List<Long> excluded, int limit) {

        List<NearbyDriverVO> nearby = driverGeoService.findNearby(
                cityId, lng, lat, NEARBY_RADIUS_M, limit * GEO_OVER_FETCH_FACTOR);

        List<DriverCandidateVO> result = new ArrayList<>();
        for (NearbyDriverVO n : nearby) {
            if (result.size() >= limit) {
                break;
            }
            if (excluded.contains(n.getDriverId())) {
                continue;
            }
            if (n.getStatus() == null || n.getStatus() != DRIVER_IDLE) {
                continue;
            }
            // 距离只用于排序（GEO 已按距离升序返回），不往下传：
            // trip 侧目前不需要展示距离，等做「司机还有几分钟到」时再加字段
            result.add(new DriverCandidateVO(n.getDriverId(), n.getName(),
                    n.getPlateNo(), n.getCarModel(), n.getServiceScore()));
        }

        log.debug("GEO 召回 cityId={}, lng={}, lat={}, 半径={}m, 候选={}",
                cityId, lng, lat, NEARBY_RADIUS_M, result.size());

        return result;
    }

    /** 兼容模式：全城空闲、按服务分降序（阶段 2 的逻辑） */
    private List<DriverCandidateVO> findByServiceScore(Integer cityId, List<Long> excluded, int limit) {

        List<Driver> drivers = driverMapper.selectList(
                Wrappers.<Driver>lambdaQuery()
                        .eq(Driver::getCityId, cityId)
                        .eq(Driver::getStatus, DRIVER_IDLE)
                        .notIn(!excluded.isEmpty(), Driver::getId, excluded)
                        .orderByDesc(Driver::getServiceScore)
                        .last("limit " + limit));

        return drivers.stream()
                .map(d -> new DriverCandidateVO(d.getId(), d.getName(),
                        d.getPlateNo(), d.getCarModel(), d.getServiceScore()))
                .toList();
    }

    /** 把 "2002,2003" 解析成 [2002, 2003]，忽略空串和非法值 */
    private List<Long> parseIds(String raw) {
        List<Long> ids = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return ids;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                ids.add(Long.valueOf(trimmed));
            } catch (NumberFormatException e) {
                log.warn("忽略非法司机ID: {}", trimmed);
            }
        }
        return ids;
    }
}
