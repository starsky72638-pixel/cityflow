package com.cityflow.trip.client;

import com.cityflow.trip.dto.DriverCandidateVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.util.List;

/**
 * 司机服务客户端 —— 阶段 2 唯一一处跨进程调用。
 *
 * <p>{@code name = "cityflow-driver"} 是 Eureka 里注册的服务名，不是 URL。
 * 运行时 Feign 会做三件事：
 * <ol>
 *   <li>向 Eureka 问「cityflow-driver 有哪些存活实例」</li>
 *   <li>按负载均衡策略选一个（默认轮询）</li>
 *   <li>拼出 http://<实例IP>:8082/drivers/candidates?... 发请求，把 JSON 反序列化回来</li>
 * </ol>
 *
 * <p>所以这里看不到任何 IP 和端口——这正是服务发现的价值：driver 换机器、
 * 加实例、改端口，这边一行代码都不用动。
 *
 * <p>阶段 2 还没做容错：driver 挂了，这里会直接抛异常，最终变成 500。
 * 阶段 5 会套 Resilience4j 做熔断降级（比如降级成「从本地缓存拿上次的候选列表」）。
 */
@FeignClient(name = "cityflow-driver")
public interface DriverClient {

    /**
     * 召回候选司机。
     *
     * @param cityId     城市ID
     * @param lng        上车点经度。传了就走 Redis GEO，返回 3 公里内按距离升序的司机
     * @param lat        上车点纬度
     * @param excludeIds 已派过的司机ID，逗号分隔。用 String 而不是 List&lt;Long&gt;，
     *                   因为 Feign 传集合类型的 query 参数时编码方式不确定
     *                   （可能变成 excludeIds[0]=2002），服务端接不到
     * @param limit      最多返回几个
     */
    @GetMapping("/drivers/candidates")
    List<DriverCandidateVO> findCandidates(@RequestParam("cityId") Integer cityId,
                                           @RequestParam(value = "lng", required = false) BigDecimal lng,
                                           @RequestParam(value = "lat", required = false) BigDecimal lat,
                                           @RequestParam(value = "excludeIds", required = false) String excludeIds,
                                           @RequestParam(value = "limit", defaultValue = "10") int limit);

    /** 单个司机详情，用于校验司机是否存在 */
    @GetMapping("/drivers/{id}")
    DriverCandidateVO getById(@PathVariable("id") Long id);
}
