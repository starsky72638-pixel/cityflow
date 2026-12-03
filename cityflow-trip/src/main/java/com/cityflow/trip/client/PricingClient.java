package com.cityflow.trip.client;

import com.cityflow.trip.dto.QuoteRequest;
import com.cityflow.trip.dto.QuoteResult;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 计价服务客户端。
 *
 * <p>这是全项目第二处跨进程调用，但性质与第一处（DriverClient）完全不同：
 *
 * <table border="1">
 *   <tr><th></th><th>DriverClient（派单）</th><th>PricingClient（结算）</th></tr>
 *   <tr><td>查询类型</td><td>读，幂等</td><td>纯计算，幂等</td></tr>
 *   <tr><td>失败后果</td><td>派不了单</td><td><b>订单卡在「行程中」出不来</b></td></tr>
 *   <tr><td>阶段 1 时</td><td>本地 SQL</td><td><b>本地纯函数，永不失败</b></td></tr>
 * </table>
 *
 * <p>第二行的差异值得注意：pricing 本来是「不可能失败的计算」，拆出去后变成了
 * 「可能超时、可能连不上的远程调用」。这是拆服务最需要权衡的代价——
 * 换来的是「改价不用重新发布 trip 服务」。
 *
 * <p>阶段 5 会用 Resilience4j 加降级：pricing 不可用时退回本地缓存的规则计算，
 * 保证订单能正常结束。
 */
@FeignClient(name = "cityflow-pricing")
public interface PricingClient {

    @PostMapping("/pricing/quote")
    QuoteResult quote(@RequestBody QuoteRequest req);
}
