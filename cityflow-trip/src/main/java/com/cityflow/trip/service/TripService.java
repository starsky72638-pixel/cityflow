package com.cityflow.trip.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cityflow.trip.client.DriverClient;
import com.cityflow.trip.dto.CancelTripRequest;
import com.cityflow.trip.dto.CreateTripRequest;
import com.cityflow.trip.dto.DispatchResult;
import com.cityflow.trip.dto.DriverCandidateVO;
import com.cityflow.trip.dto.FinishTripRequest;
import com.cityflow.trip.dto.QuoteRequest;
import com.cityflow.trip.dto.QuoteResult;
import com.cityflow.trip.entity.DispatchRecord;
import com.cityflow.trip.entity.Passenger;
import com.cityflow.trip.entity.Trip;
import com.cityflow.trip.entity.TripStatusLog;
import com.cityflow.trip.enums.DispatchStatus;
import com.cityflow.trip.enums.TripStatus;
import com.cityflow.trip.event.TripEventPayload;
import com.cityflow.trip.exception.BizException;
import com.cityflow.trip.mapper.DispatchRecordMapper;
import com.cityflow.trip.mapper.PassengerMapper;
import com.cityflow.trip.mapper.TripMapper;
import com.cityflow.trip.mapper.TripStatusLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 订单服务（阶段 2 版）。
 *
 * <p>和阶段 1 的差别只有一处，但这一处很关键：
 * 派单时的「查候选司机」从 {@code driverMapper.selectList(...)} 变成了
 * {@code driverClient.findCandidates(...)}——从本地 SQL 变成跨进程 HTTP 调用。
 *
 * <p>随之而来的新问题，全部是单体时代不存在的：
 * <ul>
 *   <li>driver 服务没启动 → Feign 抛异常，派单直接失败（阶段 1 不会）</li>
 *   <li>driver 服务响应慢 → 整个派单接口被拖慢（阶段 1 是本地查询，微秒级）</li>
 *   <li>注册表还没同步 → 明明服务起来了却调不到（阶段 1 没有这个概念）</li>
 * </ul>
 * 这就是拆服务的真实代价。阶段 5 用熔断降级来应对，阶段 2 先让它跑通。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TripService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 派单超时秒数，真实 15 秒，本地测试放宽 */
    private static final int DISPATCH_TIMEOUT_SECONDS = 60;

    private static final int OPERATOR_PASSENGER = 1;
    private static final int OPERATOR_DRIVER = 2;
    private static final int OPERATOR_SYSTEM = 3;

    /** 取消方：系统超时。1 乘客 / 2 司机 / 3 系统 */
    private static final int CANCEL_BY_SYSTEM = 3;

    private final TripMapper tripMapper;
    private final PassengerMapper passengerMapper;
    private final DispatchRecordMapper dispatchRecordMapper;
    private final TripStatusLogMapper tripStatusLogMapper;

    /** 跨进程调用司机服务，替代阶段 1 的 DriverMapper */
    private final DriverClient driverClient;

    /**
     * 跨进程调用计价服务，替代阶段 1 的 calcFare() 本地计算。
     *
     * <p>计价规则（起步价、里程单价、时长单价）已经全部搬到 pricing 服务，
     * trip 这边不再持有任何价格常量——这是边界真正划清了的标志：
     * 如果这里还剩一个 13.00，说明没拆干净。
     *
     * <p>注意类型是 PricingGateway 而不是 PricingClient：
     * 网关层负责熔断降级，这里只关心「拿到价格」或「没拿到」。
     */
    private final PricingGateway pricingGateway;

    /**
     * 事件发布器（Spring 的，不是 Kafka 的）。
     *
     * <p>这里发布的是「事务内事件」，真正发 Kafka 的动作由 TripEventPublisher
     * 在事务提交后执行。两层分开是为了保证「数据没提交就不会发消息」。
     */
    private final ApplicationEventPublisher applicationEventPublisher;

    /** 派单超时用的延迟队列 */
    private final TripDelayQueue tripDelayQueue;

    // =========================================================================
    // 创建
    // =========================================================================

    @Transactional(rollbackFor = Exception.class)
    public Trip create(CreateTripRequest req) {

        // passenger 表还在 cf_trip，这里仍是本地查询。
        // 阶段 2 第二批建 user 服务后，这一步会变成 Feign 调用。
        Passenger passenger = passengerMapper.selectById(req.getPassengerId());
        if (passenger == null) {
            throw new BizException(404, "乘客不存在: " + req.getPassengerId());
        }

        long id = IdWorker.getId();

        Trip trip = new Trip();
        trip.setId(id);
        trip.setTripNo("T" + LocalDate.now().format(DATE_FMT) + id);
        trip.setPassengerId(req.getPassengerId());
        trip.setCityId(req.getCityId());
        trip.setStatus(TripStatus.PENDING.getCode());

        trip.setOriginLng(req.getOriginLng());
        trip.setOriginLat(req.getOriginLat());
        trip.setOriginAddress(req.getOriginAddress());
        trip.setDestLng(req.getDestLng());
        trip.setDestLat(req.getDestLat());
        trip.setDestAddress(req.getDestAddress());

        trip.setDispatchAttempt(0);

        tripMapper.insert(trip);

        log.info("订单创建成功 tripId={}, tripNo={}", id, trip.getTripNo());
        return tripMapper.selectById(id);
    }

    // =========================================================================
    // 派单 / 接单
    // =========================================================================

    /**
     * 派单：PENDING(0) → DISPATCHING(1)。
     *
     * <p><b>与阶段 1 的唯一区别在第 2 步</b>：候选司机不再由本地 SQL 查出来，
     * 而是调 driver 服务。trip 服务从此不碰 driver 表，也不知道它在哪个库。
     *
     * <p>注意事务边界：Feign 调用发生在事务内。如果 Feign 超时，事务会回滚，
     * 但 driver 那边可能已经收到了请求（只是响应慢）。所以被调用的接口必须是
     * <b>只读/幂等</b>的——候选召回天然满足，这是它能放进事务的前提。
     */
    @Transactional(rollbackFor = Exception.class)
    public DispatchResult dispatch(Long tripId) {

        Trip trip = requireTrip(tripId);

        TripStatus current = TripStatus.of(trip.getStatus());
        if (current != TripStatus.PENDING) {
            throw new BizException(409, "订单当前状态不可派单: " + current.getDesc());
        }

        List<DispatchRecord> history = dispatchRecordMapper.selectList(
                Wrappers.<DispatchRecord>lambdaQuery().eq(DispatchRecord::getTripId, tripId));

        Set<Long> dispatchedDriverIds = history.stream()
                .map(DispatchRecord::getDriverId)
                .collect(Collectors.toSet());
        int attemptNo = history.size() + 1;

        // 排除两类司机：
        //   1. 这单已经派过的（防重复派给同一人）
        //   2. 正在服务其他订单的（active_driver_id 非空）
        //
        // 第 2 类不能省。driver 服务的候选接口只按 driver.status 筛，
        // 而 driver.status 从阶段 1 起就没随接单变化过（在线状态权威值留给 Redis），
        // 所以它分不清「空闲」和「正在服务中」。占用关系存在 trip 库，
        // 只能由 trip 自己算出来传给 driver —— 这是拆服务后信息不对称的典型处理方式。
        //
        // 不排除第 2 类的后果：派单成功、接单时报「数据冲突」，
        // 用户侧表现是「派了但接不了」，排查成本极高。
        Set<Long> excludedDriverIds = new java.util.HashSet<>(dispatchedDriverIds);
        List<Trip> busyTrips = tripMapper.selectList(
                Wrappers.<Trip>lambdaQuery()
                        .select(Trip::getActiveDriverId)
                        .isNotNull(Trip::getActiveDriverId));
        for (Trip busy : busyTrips) {
            excludedDriverIds.add(busy.getActiveDriverId());
        }

        String excludeIds = excludedDriverIds.isEmpty()
                ? null
                : excludedDriverIds.stream().map(String::valueOf).collect(Collectors.joining(","));

        // ↓↓↓ 阶段 3：传上车点坐标，driver 服务走 Redis GEO 按距离召回 ↓↓↓
        // 不传坐标的话会退回阶段 2 的「全城按服务分排序」，两种方式都能跑
        List<DriverCandidateVO> candidates = driverClient.findCandidates(
                trip.getCityId(), trip.getOriginLng(), trip.getOriginLat(), excludeIds, 1);

        if (candidates.isEmpty()) {
            throw new BizException(409, "当前城市无可用司机");
        }
        DriverCandidateVO driver = candidates.get(0);

        LocalDateTime now = LocalDateTime.now();

        DispatchRecord record = new DispatchRecord();
        record.setId(IdWorker.getId());
        record.setTripId(tripId);
        record.setDriverId(driver.getId());
        record.setAttemptNo(attemptNo);
        record.setStatus(DispatchStatus.PUSHED.getCode());
        record.setScore(driver.getServiceScore());
        record.setExpireAt(now.plusSeconds(DISPATCH_TIMEOUT_SECONDS));
        dispatchRecordMapper.insert(record);

        Trip update = new Trip();
        update.setId(tripId);
        update.setStatus(TripStatus.DISPATCHING.getCode());
        update.setDispatchAttempt(attemptNo);
        update.setVersion(trip.getVersion());

        int rows = tripMapper.update(update, Wrappers.<Trip>lambdaUpdate()
                .eq(Trip::getId, tripId)
                .eq(Trip::getStatus, TripStatus.PENDING.getCode()));
        if (rows == 0) {
            throw new BizException(409, "订单状态已变更，派单失败");
        }

        saveLog(tripId, TripStatus.PENDING, TripStatus.DISPATCHING, OPERATOR_SYSTEM,
                null, "派单给司机 " + driver.getId());

        publishEvent(trip, TripStatus.PENDING, TripStatus.DISPATCHING,
                OPERATOR_SYSTEM, null, driver.getId());

        // 投递延迟任务：DISPATCH_TIMEOUT_SECONDS 后如果还没人接单，由扫描器自动取消。
        //
        // 这一步在事务内执行，但 Redis 不受 Spring 事务管理——
        // 如果事务回滚，ZSet 里会留下一个孤儿 tripId。
        // 不用管它：扫描时会发现订单状态不是 DISPATCHING，直接出队，没有副作用。
        tripDelayQueue.schedule(tripId, DISPATCH_TIMEOUT_SECONDS);

        log.info("派单成功 tripId={}, driverId={}, attempt={}", tripId, driver.getId(), attemptNo);

        return new DispatchResult(tripId, driver.getId(), record.getId(), attemptNo,
                record.getExpireAt().toString());
    }

    /**
     * 接单：DISPATCHING(1) → ACCEPTED(2)。
     *
     * <p>和阶段 1 相比少了一次「司机是否存在」的校验——那本来是本地查 driver 表，
     * 现在要么变成一次远程调用，要么不做。
     *
     * <p><b>选择不做</b>：下面的 dispatch_record 校验已经隐含了司机身份——
     * 只有被派过单的司机才能在这里查到记录。再造一次远程调用，只增加失败面，不增加安全性。
     * 「不要为了形式的严谨去多打一次 RPC」是拆服务后必须养成的判断。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip accept(Long tripId, Long driverId) {

        Trip trip = requireTrip(tripId);

        TripStatus current = TripStatus.of(trip.getStatus());
        if (!current.canTransitionTo(TripStatus.ACCEPTED)) {
            throw new BizException(409, "订单当前状态不可接单: " + current.getDesc());
        }

        DispatchRecord record = dispatchRecordMapper.selectOne(
                Wrappers.<DispatchRecord>lambdaQuery()
                        .eq(DispatchRecord::getTripId, tripId)
                        .eq(DispatchRecord::getDriverId, driverId));
        if (record == null) {
            throw new BizException(403, "该司机未被派此单");
        }
        if (record.getStatus() != DispatchStatus.PUSHED.getCode()) {
            throw new BizException(409, "该派单已处理过: "
                    + DispatchStatus.of(record.getStatus()).getDesc());
        }
        if (record.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BizException(410, "派单已超时");
        }

        LocalDateTime now = LocalDateTime.now();

        Trip update = new Trip();
        update.setId(tripId);
        update.setStatus(TripStatus.ACCEPTED.getCode());
        update.setDriverId(driverId);
        update.setActiveDriverId(driverId);
        update.setAcceptedAt(now);
        update.setVersion(trip.getVersion());

        int rows = tripMapper.update(update, Wrappers.<Trip>lambdaUpdate()
                .eq(Trip::getId, tripId)
                .eq(Trip::getStatus, TripStatus.DISPATCHING.getCode()));
        if (rows == 0) {
            throw new BizException(409, "订单已被其他司机接走");
        }

        DispatchRecord recordUpdate = new DispatchRecord();
        recordUpdate.setId(record.getId());
        recordUpdate.setStatus(DispatchStatus.ACCEPTED.getCode());
        recordUpdate.setRespondedAt(now);
        dispatchRecordMapper.updateById(recordUpdate);

        saveLog(tripId, TripStatus.DISPATCHING, TripStatus.ACCEPTED, OPERATOR_DRIVER,
                driverId, "司机接单");

        publishEvent(trip, TripStatus.DISPATCHING, TripStatus.ACCEPTED,
                OPERATOR_DRIVER, driverId, driverId);

        // 接单成功，把延迟任务撤掉，不必等到期再被扫出来
        tripDelayQueue.cancel(tripId);

        log.info("接单成功 tripId={}, driverId={}", tripId, driverId);
        return tripMapper.selectById(tripId);
    }

    // =========================================================================
    // 行程推进
    // =========================================================================

    @Transactional(rollbackFor = Exception.class)
    public Trip arrive(Long tripId, Long driverId) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, driverId);
        return changeStatus(trip, TripStatus.ARRIVED, OPERATOR_DRIVER, driverId,
                "司机到达上车点", null);
    }

    @Transactional(rollbackFor = Exception.class)
    public Trip start(Long tripId, Long driverId) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, driverId);
        return changeStatus(trip, TripStatus.IN_TRIP, OPERATOR_DRIVER, driverId,
                "乘客上车，开始行程",
                w -> w.set(Trip::getStartedAt, LocalDateTime.now()));
    }

    /**
     * 到达目的地：IN_TRIP(4) → COMPLETED(5)，同时算费用并释放司机。
     *
     * <p><b>pricing 不可用时的行为</b>：订单【照常】推进到已完成，
     * 只是 actualFarA 留空并打错误日志。理由：
     * 订单卡在「行程中」出不来，比「这单费用待补算」严重得多——
     * 前者司机接不了下一单、乘客付不了款，后者只是账目延后。
     *
     * <p>这是典型的「业务连续性优先于数据完整性」，也是熔断降级的核心价值：
     * 不是让系统假装正常，而是让损失可控。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip finish(Long tripId, FinishTripRequest req) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, req.getDriverId());

        QuoteResult quote = pricingGateway.quote(
                new QuoteRequest(trip.getCityId(), req.getDistanceM(), req.getDurationS()));

        BigDecimal fare = null;

        if (quote == null) {
            // 降级路径：计价服务不可用，费用留空
            log.error("计价降级：本单费用待补算 tripId={}, distanceM={}, durationS={}",
                    tripId, req.getDistanceM(), req.getDurationS());
        } else {
            fare = quote.getTotalFare();
            log.info("计价结果 tripId={}, base={}, distance={}, time={}, total={}",
                    tripId, quote.getBaseFare(), quote.getDistanceFare(),
                    quote.getTimeFare(), quote.getTotalFare());
        }

        BigDecimal finalFare = fare;

        return changeStatus(trip, TripStatus.COMPLETED, OPERATOR_DRIVER, req.getDriverId(),
                "到达目的地，行程结束",
                w -> w.set(Trip::getFinishedAt, LocalDateTime.now())
                        .set(Trip::getActualDistanceM, req.getDistanceM())
                        .set(Trip::getActualDurationS, req.getDurationS())
                        .set(Trip::getActualFare, finalFare)
                        .set(Trip::getActiveDriverId, null));
    }

    @Transactional(rollbackFor = Exception.class)
    public Trip pay(Long tripId) {
        Trip trip = requireTrip(tripId);
        return changeStatus(trip, TripStatus.PAID, OPERATOR_SYSTEM, null,
                "支付成功",
                w -> w.set(Trip::getPaidAt, LocalDateTime.now()));
    }

    /**
     * 取消：0/1/2/3 任一状态 → CANCELLED(7)，必须释放 active_driver_id。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip cancel(Long tripId, CancelTripRequest req) {
        Trip trip = requireTrip(tripId);

        Long operatorId = req.getCancelBy() == OPERATOR_DRIVER
                ? trip.getDriverId()
                : trip.getPassengerId();

        return changeStatus(trip, TripStatus.CANCELLED, req.getCancelBy(), operatorId,
                req.getReason() == null ? "取消订单" : req.getReason(),
                w -> w.set(Trip::getActiveDriverId, null)
                        .set(Trip::getCancelBy, req.getCancelBy())
                        .set(Trip::getCancelReason, req.getReason()));
    }

    /**
     * 派单超时自动取消 —— 由 TripTimeoutScanner 调用。
     *
     * <p>只处理仍处于 DISPATCHING 的订单。其他情况（已被接单、已取消、
     * 订单不存在）一律返回 false，让调用方安静出队。
     *
     * <p>并发安全不靠锁：多个实例同时扫到同一单时，都会走到
     * {@code changeStatus} 里的 {@code WHERE status = 1} CAS 更新，
     * 只有一个能改成功，另一个影响行数为 0，什么也不发生。
     *
     * @return true 表示本次真的取消了；false 表示状态已变，无需处理
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelIfStillDispatching(Long tripId) {

        Trip trip = tripMapper.selectById(tripId);
        if (trip == null) {
            log.debug("超时任务对应订单不存在，忽略 tripId={}", tripId);
            return false;
        }

        TripStatus current = TripStatus.of(trip.getStatus());
        if (current != TripStatus.DISPATCHING) {
            log.debug("订单已不在派单中，无需取消 tripId={}, status={}",
                    tripId, current.getDesc());
            return false;
        }

        changeStatus(trip, TripStatus.CANCELLED, OPERATOR_SYSTEM, null,
                "派单超时，系统自动取消",
                w -> w.set(Trip::getActiveDriverId, null)
                        .set(Trip::getCancelBy, CANCEL_BY_SYSTEM)
                        .set(Trip::getCancelReason, "派单超时未接单"));

        log.info("派单超时自动取消成功 tripId={}", tripId);
        return true;
    }

    // =========================================================================
    // 内部工具
    // =========================================================================

    /**
     * 纯状态推进的统一入口：校验白名单 → CAS 更新 → 写流水。
     * 和阶段 1 完全一致，拆服务不影响这段逻辑。
     */
    private Trip changeStatus(Trip trip, TripStatus to, int operatorType, Long operatorId,
                              String remark, Consumer<LambdaUpdateWrapper<Trip>> extraSets) {

        TripStatus from = TripStatus.of(trip.getStatus());

        if (!from.canTransitionTo(to)) {
            throw new BizException(409,
                    "订单状态不能从「" + from.getDesc() + "」变更为「" + to.getDesc() + "」");
        }

        LambdaUpdateWrapper<Trip> wrapper = Wrappers.<Trip>lambdaUpdate()
                .set(Trip::getStatus, to.getCode())
                .set(Trip::getVersion, trip.getVersion() + 1)
                .eq(Trip::getId, trip.getId())
                .eq(Trip::getStatus, from.getCode())
                .eq(Trip::getVersion, trip.getVersion());

        if (extraSets != null) {
            extraSets.accept(wrapper);
        }

        if (tripMapper.update(null, wrapper) == 0) {
            throw new BizException(409, "订单状态已变更，请刷新后重试");
        }

        saveLog(trip.getId(), from, to, operatorType, operatorId, remark);

        publishEvent(trip, from, to, operatorType, operatorId, trip.getDriverId());

        log.info("状态流转 tripId={}, {} -> {}", trip.getId(), from.getDesc(), to.getDesc());
        return tripMapper.selectById(trip.getId());
    }

    /**
     * 发布订单事件。
     *
     * <p>这里只是 publish 到 Spring 的事件总线，方法返回时消息还没发出去——
     * 真正 send 给 Kafka 是在事务提交之后（见 TripEventPublisher）。
     *
     * <p>driverId 单独传而不是直接读 trip.getDriverId()：
     * dispatch/accept 时 trip 是变更【前】的快照，driverId 还是旧值（null），
     * 用新值才能让下游知道这单派给了谁。
     */
    private void publishEvent(Trip trip, TripStatus from, TripStatus to,
                              int operatorType, Long operatorId, Long driverId) {
        TripEventPayload payload = TripEventPayload.of(
                UUID.randomUUID().toString(),
                eventTypeOf(to),
                trip.getId(),
                trip.getTripNo(),
                trip.getPassengerId(),
                driverId,
                trip.getCityId(),
                from.getCode(),
                to.getCode(),
                operatorType,
                operatorId,
                trip.getOriginAddress(),
                trip.getDestAddress());

        applicationEventPublisher.publishEvent(payload);
    }

    /**
     * 状态 → 事件类型。
     *
     * <p>用语义化名字（trip.accepted）而不是数字（2），消费端按字符串订阅，
     * 加了新状态也不会影响已有消费者——它们不认识的事件直接忽略即可。
     */
    private String eventTypeOf(TripStatus to) {
        return switch (to) {
            case DISPATCHING -> "trip.dispatching";
            case ACCEPTED -> "trip.accepted";
            case ARRIVED -> "trip.arrived";
            case IN_TRIP -> "trip.started";
            case COMPLETED -> "trip.completed";
            case PAID -> "trip.paid";
            case CANCELLED -> "trip.cancelled";
            default -> "trip.pending";
        };
    }

    private void saveLog(Long tripId, TripStatus from, TripStatus to,
                         int operatorType, Long operatorId, String remark) {
        TripStatusLog statusLog = new TripStatusLog();
        statusLog.setId(IdWorker.getId());
        statusLog.setTripId(tripId);
        statusLog.setFromStatus(from.getCode());
        statusLog.setToStatus(to.getCode());
        statusLog.setOperatorType(operatorType);
        statusLog.setOperatorId(operatorId);
        statusLog.setRemark(remark);
        tripStatusLogMapper.insert(statusLog);
    }

    private Trip requireTrip(Long tripId) {
        Trip trip = tripMapper.selectById(tripId);
        if (trip == null) {
            throw new BizException(404, "订单不存在: " + tripId);
        }
        return trip;
    }

    private void requireOwnDriver(Trip trip, Long driverId) {
        if (driverId == null) {
            throw new BizException(400, "司机ID不能为空");
        }
        if (!driverId.equals(trip.getDriverId())) {
            throw new BizException(403, "该订单不属于此司机，当前司机: " + trip.getDriverId());
        }
    }

    public Trip getById(Long id) {
        return requireTrip(id);
    }

    public List<TripStatusLog> listStatusLog(Long tripId) {
        requireTrip(tripId);
        return tripStatusLogMapper.selectList(
                Wrappers.<TripStatusLog>lambdaQuery()
                        .eq(TripStatusLog::getTripId, tripId)
                        .orderByAsc(TripStatusLog::getCreatedAt));
    }
}
