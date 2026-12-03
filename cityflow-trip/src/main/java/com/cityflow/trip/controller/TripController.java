package com.cityflow.trip.controller;

import com.cityflow.trip.dto.AcceptTripRequest;
import com.cityflow.trip.dto.CancelTripRequest;
import com.cityflow.trip.dto.CreateTripRequest;
import com.cityflow.trip.dto.DispatchResult;
import com.cityflow.trip.dto.DriverActionRequest;
import com.cityflow.trip.dto.FinishTripRequest;
import com.cityflow.trip.entity.Trip;
import com.cityflow.trip.entity.TripStatusLog;
import com.cityflow.trip.service.TripService;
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
 * <p>路径前缀是 /trips，不是阶段 1 的 /api/trips。
 * /api 由网关对外提供并在转发时剥掉，服务内部不关心对外路径。
 */
@RestController
@RequestMapping("/trips")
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

    @PostMapping("/{id}/dispatch")
    public DispatchResult dispatch(@PathVariable Long id) {
        return tripService.dispatch(id);
    }

    @PostMapping("/{id}/accept")
    public Trip accept(@PathVariable Long id, @RequestBody @Valid AcceptTripRequest req) {
        return tripService.accept(id, req.getDriverId());
    }

    @PostMapping("/{id}/arrive")
    public Trip arrive(@PathVariable Long id, @RequestBody @Valid DriverActionRequest req) {
        return tripService.arrive(id, req.getDriverId());
    }

    @PostMapping("/{id}/start")
    public Trip start(@PathVariable Long id, @RequestBody @Valid DriverActionRequest req) {
        return tripService.start(id, req.getDriverId());
    }

    @PostMapping("/{id}/finish")
    public Trip finish(@PathVariable Long id, @RequestBody @Valid FinishTripRequest req) {
        return tripService.finish(id, req);
    }

    @PostMapping("/{id}/pay")
    public Trip pay(@PathVariable Long id) {
        return tripService.pay(id);
    }

    @PostMapping("/{id}/cancel")
    public Trip cancel(@PathVariable Long id, @RequestBody @Valid CancelTripRequest req) {
        return tripService.cancel(id, req);
    }

    @GetMapping("/{id}/logs")
    public List<TripStatusLog> logs(@PathVariable Long id) {
        return tripService.listStatusLog(id);
    }
}
