package com.cityflow.driver.controller;

import com.cityflow.driver.dto.DriverCandidateVO;
import com.cityflow.driver.dto.LocationReportPayload;
import com.cityflow.driver.dto.LocationReportRequest;
import com.cityflow.driver.dto.NearbyDriverVO;
import com.cityflow.driver.entity.Driver;
import com.cityflow.driver.service.DriverGeoService;
import com.cityflow.driver.service.DriverService;
import com.cityflow.driver.service.LocationIngestService;
import com.cityflow.driver.service.LocationProducer;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 司机接口。
 *
 * <p>注意路径前缀是 /drivers，不是 /api/drivers。
 * /api 前缀由网关统一对外提供并在转发时剥掉，服务内部不关心对外路径长什么样。
 * 这样将来对外 API 改版本（/v2/drivers），只改网关，不动服务。
 */
@RestController
@RequestMapping("/drivers")
@RequiredArgsConstructor
public class DriverController {

    private final DriverService driverService;
    private final DriverGeoService driverGeoService;
    private final LocationIngestService locationIngestService;
    private final LocationProducer locationProducer;

    /** GET /drivers              全部司机 */
    /** GET /drivers?online=true  只查空闲司机 */
    @GetMapping
    public List<Driver> list(@RequestParam(required = false) Boolean online) {
        return driverService.list(online);
    }

    /**
     * GET /drivers/candidates?cityId=1&lng=116.404&lat=39.915&excludeIds=2002&limit=1
     *
     * <p>传了 lng/lat 走 Redis GEO（3 公里内按距离升序）；
     * 不传走 SQL（全城按服务分降序）。trip 派单时会传上车点坐标。
     */
    @GetMapping("/candidates")
    public List<DriverCandidateVO> candidates(@RequestParam Integer cityId,
                                              @RequestParam(required = false) BigDecimal lng,
                                              @RequestParam(required = false) BigDecimal lat,
                                              @RequestParam(required = false) String excludeIds,
                                              @RequestParam(defaultValue = "10") int limit) {
        return driverService.findCandidates(cityId, lng, lat, excludeIds, limit);
    }

    /**
     * 查附近司机（直接看 GEO 结果，不经过状态过滤），用于验证 GEO 数据。
     * GET /drivers/nearby?cityId=1&lng=116.404&lat=39.915&radius=3000
     */
    @GetMapping("/nearby")
    public List<NearbyDriverVO> nearby(@RequestParam Integer cityId,
                                       @RequestParam double lng,
                                       @RequestParam double lat,
                                       @RequestParam(defaultValue = "3000") int radius,
                                       @RequestParam(defaultValue = "10") int limit) {
        return driverGeoService.findNearby(cityId, lng, lat, radius, limit);
    }

    /**
     * 司机上报位置。司机端每 5 秒调一次。
     * POST /drivers/2001/location  {"lng":116.404,"lat":39.915}
     */
    @PostMapping("/{id}/location")
    public Map<String, Object> reportLocation(@PathVariable Long id,
                                              @RequestBody @Valid LocationReportRequest req) {
        driverGeoService.reportLocation(id, req.getLng(), req.getLat());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("driverId", id);
        body.put("lng", req.getLng());
        body.put("lat", req.getLat());
        return body;
    }

    /**
     * 【同步版】上报位置，请求线程里把两件事都做完才返回。
     *
     * <p>链路：查司机 → GEOADD → INSERT 轨迹表 → 200
     *
     * <p>这是对照组。它的耗时直接等于「MySQL 插入有多快」，
     * 压测时 QPS 会被轨迹表写入速度死死卡住——这正是我们要证明的问题。
     */
    @PostMapping("/{id}/location/sync")
    public Map<String, Object> reportLocationSync(@PathVariable Long id,
                                                  @RequestBody @Valid LocationReportRequest req) {
        locationIngestService.ingest(id, req.getLng(), req.getLat(), LocalDateTime.now());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("driverId", id);
        body.put("mode", "sync");
        body.put("lng", req.getLng());
        body.put("lat", req.getLat());
        body.put("archived", true);
        return body;
    }

    /**
     * 【异步版】上报位置，只投递 Kafka 就返回 202。
     *
     * <p>链路：查 Kafka 分区 → send → 202（微秒级）
     *
     * <p><b>202 Accepted 而不是 200：</b>语义是「我收到了，正在处理，但不保证已经生效」。
     * 用 200 会让调用方误以为位置已经可查。
     *
     * <p><b>代价必须说清：</b>这一版不校验司机是否存在（校验要查库，就把同步的开销又拉回来了），
     * 所以非法 driverId 要到消费端才会报错。异步受理天然如此——返回快，
     * 但把「校验」和「失败处理」都推迟到了调用方看不见的地方。真实系统靠死信队列兜这类失败。
     */
    @PostMapping("/{id}/location/async")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> reportLocationAsync(@PathVariable Long id,
                                                   @RequestBody @Valid LocationReportRequest req) {
        LocationReportPayload payload = new LocationReportPayload();
        payload.setDriverId(id);
        payload.setLng(req.getLng().doubleValue());
        payload.setLat(req.getLat().doubleValue());
        payload.setReportedAtMillis(System.currentTimeMillis());
        locationProducer.send(payload);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("driverId", id);
        body.put("mode", "async");
        body.put("accepted", true);
        body.put("note", "已入队，稍后由消费者写入轨迹表");
        return body;
    }

    @GetMapping("/{id}")
    public Driver get(@PathVariable Long id) {
        return driverService.getById(id);
    }
}
