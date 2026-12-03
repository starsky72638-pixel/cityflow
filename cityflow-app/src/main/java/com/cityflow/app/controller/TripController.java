package com.cityflow.app.controller;

import com.cityflow.app.dto.AcceptTripRequest;
import com.cityflow.app.dto.CancelTripRequest;
import com.cityflow.app.dto.CreateTripRequest;
import com.cityflow.app.dto.DispatchResult;
import com.cityflow.app.dto.DriverActionRequest;
import com.cityflow.app.dto.FinishTripRequest;
import com.cityflow.app.entity.Trip;
import com.cityflow.app.entity.TripStatusLog;
import com.cityflow.app.service.TripService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 订单接口。
 *
 * <p>两个接口：
 * <ul>
 *   <li>POST /api/trips       创建订单，返回 201</li>
 *   <li>GET  /api/trips/{id}  查订单详情</li>
 * </ul>
 *
 * <p>@Valid 不能省，省了之后 CreateTripRequest 上的校验注解全部失效，
 * 而且不会报错——只是不生效。这是又一个"配错了静默失效"的地方。
 *
 * <p>当前直接返回实体。做返回体封装（VO + 统一 R 结构）时，
 * 这里会换成 TripVO，把 deleted、version 这类内部字段屏蔽掉。
 */
@RestController
@RequestMapping("/api/trips")
@RequiredArgsConstructor
public class TripController {

    private final TripService tripService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Trip create(@RequestBody @Valid CreateTripRequest req) {
        return tripService.create(req);
    }

    @GetMapping("/{id}")
    public Trip get(@PathVariable Long id) {
        return tripService.getById(id);
    }

    /**
     * 派单：PENDING(0) → DISPATCHING(1)。
     * 同一个订单重复调用会返回 409，不会派第二次。
     */
    @PostMapping("/{id}/dispatch")
    public DispatchResult dispatch(@PathVariable Long id) {
        return tripService.dispatch(id);
    }

    /**
     * 接单：DISPATCHING(1) → ACCEPTED(2)。
     * 并发下这两个返回 409 是正确行为，不是 bug：
     * 订单已被别人接走、或该司机已经有进行中的订单。
     */
    @PostMapping("/{id}/accept")
    public Trip accept(@PathVariable Long id, @RequestBody @Valid AcceptTripRequest req) {
        return tripService.accept(id, req.getDriverId());
    }

    /** 司机到达上车点：2 已接单 → 3 已到达 */
    @PostMapping("/{id}/arrive")
    public Trip arrive(@PathVariable Long id, @RequestBody @Valid DriverActionRequest req) {
        return tripService.arrive(id, req.getDriverId());
    }

    /** 乘客上车，开始行程：3 已到达 → 4 行程中 */
    @PostMapping("/{id}/start")
    public Trip start(@PathVariable Long id, @RequestBody @Valid DriverActionRequest req) {
        return tripService.start(id, req.getDriverId());
    }

    /** 到达目的地：4 行程中 → 5 已完成，费用由服务端按规则算出 */
    @PostMapping("/{id}/finish")
    public Trip finish(@PathVariable Long id, @RequestBody @Valid FinishTripRequest req) {
        return tripService.finish(id, req);
    }

    /** 支付完成：5 已完成 → 6 已支付，终态 */
    @PostMapping("/{id}/pay")
    public Trip pay(@PathVariable Long id) {
        return tripService.pay(id);
    }

    /** 取消：0/1/2/3 任一状态 → 7 已取消，终态 */
    @PostMapping("/{id}/cancel")
    public Trip cancel(@PathVariable Long id, @RequestBody @Valid CancelTripRequest req) {
        return tripService.cancel(id, req);
    }

    /** 状态流水，按时间正序。排查「这单为什么卡住」直接看它 */
    @GetMapping("/{id}/logs")
    public List<TripStatusLog> logs(@PathVariable Long id) {
        return tripService.listStatusLog(id);
    }
}
