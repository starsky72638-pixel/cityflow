package com.cityflow.driver.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.cityflow.driver.dto.LocationReportPayload;
import com.cityflow.driver.entity.Driver;
import com.cityflow.driver.entity.DriverLocationTrack;
import com.cityflow.driver.mapper.DriverLocationTrackMapper;
import com.cityflow.driver.mapper.DriverMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 位置落地的「标准动作」：更新 Redis GEO（最新位置）+ 追加一行轨迹（历史）。
 *
 * <p><b>为什么抽成一个服务：</b>同步接口和 Kafka 消费者必须做**完全一样**的两件事，
 * 否则压测对比就不公平——一个写了库一个没写，快是应该的，说明不了任何问题。
 * 抽出来之后，两条路径的唯一差别就是「在谁的线程里执行」：
 * <ul>
 *   <li>同步：在 Tomcat 请求线程里，用户要等它做完</li>
 *   <li>异步：在 Kafka 消费者线程里，用户早就拿到 202 走了</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocationIngestService {

    private final DriverGeoService driverGeoService;
    private final DriverLocationTrackMapper trackMapper;
    /** 批量路径用：一次查出整批司机的 cityId，避免每条一次 SELECT */
    private final DriverMapper driverMapper;

    /**
     * 落地一条位置。
     *
     * <p>注意这里带 {@code @Transactional}：GEO 写失败不影响轨迹写（Redis 不在事务内），
     * 但轨迹写失败会回滚——轨迹是「可追溯」的依据，半条数据比没有更糟。
     *
     * @param reportedAt 司机上报时刻。同步路径传 now，异步路径传消息里的毫秒时间戳，
     *                   两者与 created_at 的差值就是这条位置在队列里待了多久
     */
    @Transactional(rollbackFor = Exception.class)
    public void ingest(Long driverId, BigDecimal lng, BigDecimal lat, LocalDateTime reportedAt) {

        // ① 最新位置进 Redis GEO（派单要靠它按距离召回）
        driverGeoService.reportLocation(driverId, lng, lat);

        // ② 历史位置追加到 MySQL（这是本轮的「慢下游」，同步调用时它直接决定接口耗时）
        DriverLocationTrack track = new DriverLocationTrack();
        track.setDriverId(driverId);
        track.setLng(lng);
        track.setLat(lat);
        track.setReportedAt(reportedAt);
        trackMapper.insert(track);
    }

    /**
     * 批量落地：一次查库 + 每城市一次 GEOADD + 一次多行 INSERT。
     *
     * <p><b>为什么不能只把 INSERT 改成批量：</b>原来每条消息还要
     * {@code SELECT 司机}（为了拿 cityId 拼 GEO 的 key）。只批量 INSERT 的话，
     * 500 条消息仍然要 500 次 SELECT，收益直接砍半。所以这里把「查司机」
     * 也合并成一次 {@code selectBatchIds}。
     *
     * <p>优化前的单条成本约 2.2ms（1 次 SELECT + 1 次 INSERT + 1 次提交），
     * 批量后 500 条共用 1 次 SELECT + 1 次 GEOADD + 1 次 INSERT + 1 次提交，
     * 摊到每条是亚毫秒级。
     *
     * <p><b>与单条版的语义差异：</b>单条版司机不存在会抛 404；
     * 批量版遇到不存在的司机只跳过该条并告警——不能因为一条脏数据让整批 500 条失败。
     */
    @Transactional(rollbackFor = Exception.class)
    public void ingestBatch(List<LocationReportPayload> batch) {
        if (batch == null || batch.isEmpty()) {
            return;
        }

        // ① 一次查出整批司机的 cityId（GEO key 需要它）
        Set<Long> driverIds = batch.stream()
                .map(LocationReportPayload::getDriverId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (driverIds.isEmpty()) {
            return;
        }
        Map<Long, Integer> cityByDriver = driverMapper.selectBatchIds(driverIds).stream()
                .collect(Collectors.toMap(Driver::getId, Driver::getCityId));

        // ② 按城市分组准备 GEO，同时组装轨迹行
        Map<Integer, Map<Long, double[]>> geoByCity = new LinkedHashMap<>();
        List<DriverLocationTrack> tracks = new ArrayList<>(batch.size());
        int missing = 0;

        for (LocationReportPayload p : batch) {
            Integer cityId = cityByDriver.get(p.getDriverId());
            if (cityId == null) {
                missing++;
                continue;
            }
            geoByCity.computeIfAbsent(cityId, k -> new LinkedHashMap<>())
                    .put(p.getDriverId(), new double[]{p.getLng(), p.getLat()});

            DriverLocationTrack track = new DriverLocationTrack();
            // 自定义批量 SQL 不经过 ASSIGN_ID 自动填充，主键要自己生成
            track.setId(IdWorker.getId());
            track.setDriverId(p.getDriverId());
            track.setLng(BigDecimal.valueOf(p.getLng()));
            track.setLat(BigDecimal.valueOf(p.getLat()));
            track.setReportedAt(LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(p.getReportedAtMillis()), ZoneId.systemDefault()));
            tracks.add(track);
        }

        if (missing > 0) {
            log.warn("批量落地跳过 {} 条：司机不存在", missing);
        }
        if (tracks.isEmpty()) {
            return;
        }

        // ③ 每个城市一条 GEOADD
        geoByCity.forEach(driverGeoService::addBatch);

        // ④ 一条 SQL 插 N 行（重复行由唯一索引 + INSERT IGNORE 静默跳过）
        int inserted = trackMapper.insertBatch(tracks);
        log.debug("批量落地 {} 条，实际写入 {} 条", tracks.size(), inserted);
    }
}
