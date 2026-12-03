package com.cityflow.app.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cityflow.app.dto.CancelTripRequest;
import com.cityflow.app.dto.CreateTripRequest;
import com.cityflow.app.dto.DispatchResult;
import com.cityflow.app.dto.FinishTripRequest;
import com.cityflow.app.entity.DispatchRecord;
import com.cityflow.app.entity.Driver;
import com.cityflow.app.entity.Passenger;
import com.cityflow.app.entity.Trip;
import com.cityflow.app.entity.TripStatusLog;
import com.cityflow.app.enums.DispatchStatus;
import com.cityflow.app.enums.TripStatus;
import com.cityflow.app.exception.BizException;
import com.cityflow.app.mapper.DispatchRecordMapper;
import com.cityflow.app.mapper.DriverMapper;
import com.cityflow.app.mapper.PassengerMapper;
import com.cityflow.app.mapper.TripMapper;
import com.cityflow.app.mapper.TripStatusLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 订单服务：完整生命周期 0 → 6，以及取消。
 *
 * <p>状态流转只有两个入口：
 * <ul>
 *   <li>{@link #dispatch} / {@link #accept}：除了改状态还有额外动作（召回司机、占用司机），
 *       逻辑独立，各自实现</li>
 *   <li>{@link #changeStatus}：纯状态推进（到达/上车/完成/支付/取消）统一走这里</li>
 * </ul>
 *
 * <p>所有流转都过 {@link TripStatus#canTransitionTo} 白名单，且每次变更必写
 * {@code trip_status_log}。判断转移是否合法看白名单，判断这单发生过什么看流水表，
 * 两个来源，不靠猜。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TripService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 司机空闲，对应 driver.status = 1 */
    private static final int DRIVER_IDLE = 1;

    /**
     * 派单超时秒数。
     * 真实业务是 15 秒，本地手工点菜单测试放宽到 60 秒，
     * 否则还没点完就过期，接单会拿到 410。
     */
    private static final int DISPATCH_TIMEOUT_SECONDS = 60;

    /** 操作方类型，与 trip_status_log.operator_type 对应 */
    private static final int OPERATOR_PASSENGER = 1;
    private static final int OPERATOR_DRIVER = 2;
    private static final int OPERATOR_SYSTEM = 3;

    /**
     * 阶段 1 的计价规则（硬编码）。
     * 起步价 13 元含 3 公里，超出每公里 2.5 元，另加每分钟 0.5 元时长费。
     * 阶段 2 拆出 pricing 服务后整体搬走，规则改为配置中心热更新。
     */
    private static final BigDecimal BASE_FARE = new BigDecimal("13.00");
    private static final int BASE_DISTANCE_M = 3000;
    private static final BigDecimal PER_KM_FARE = new BigDecimal("2.50");
    private static final BigDecimal PER_MINUTE_FARE = new BigDecimal("0.50");

    private final TripMapper tripMapper;
    private final PassengerMapper passengerMapper;
    private final DriverMapper driverMapper;
    private final DispatchRecordMapper dispatchRecordMapper;
    private final TripStatusLogMapper tripStatusLogMapper;

    // =========================================================================
    // 创建
    // =========================================================================

    /**
     * 创建订单，初始状态 PENDING(0)。
     *
     * <p>trip_no 用 "T + yyyyMMdd + 雪花ID"：雪花全局唯一，单号必然唯一，
     * 且肉眼能看出下单日期，不用额外查库取序列号（并发下必撞）。
     *
     * <p>创建不写状态流水：流水记录的是「转移」，创建是起点，不是转移。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip create(CreateTripRequest req) {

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
     * <p>四步：状态机校验 → 召回候选 → 写派单流水 → CAS 改状态。
     * 阶段 1 只派给一个司机（服务分最高的空闲司机），超时重派留到阶段 4。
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

        List<Driver> candidates = driverMapper.selectList(
                Wrappers.<Driver>lambdaQuery()
                        .eq(Driver::getCityId, trip.getCityId())
                        .eq(Driver::getStatus, DRIVER_IDLE)
                        .notIn(!dispatchedDriverIds.isEmpty(), Driver::getId, dispatchedDriverIds)
                        .orderByDesc(Driver::getServiceScore)
                        .last("limit 1"));

        if (candidates.isEmpty()) {
            throw new BizException(409, "当前城市无可用司机");
        }
        Driver driver = candidates.get(0);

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

        log.info("派单成功 tripId={}, driverId={}, attempt={}", tripId, driver.getId(), attemptNo);

        return new DispatchResult(tripId, driver.getId(), record.getId(), attemptNo,
                record.getExpireAt().toString());
    }

    /**
     * 接单：DISPATCHING(1) → ACCEPTED(2)。
     *
     * <p>两道并发防线：
     * <ol>
     *   <li>{@code where status = 1} —— 两个司机抢同一单，只有一个能命中</li>
     *   <li>{@code uniq_active_driver} 唯一索引 —— 同一司机占两单，第二个 UPDATE 抛
     *       DuplicateKeyException，全局处理器转 409</li>
     * </ol>
     *
     * <p>MySQL 唯一索引对多个 NULL 不生效，所以未接单的订单（active_driver_id = NULL）
     * 互不冲突，已接单的才互斥——整个防重设计靠的就是这个特性。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip accept(Long tripId, Long driverId) {

        Trip trip = requireTrip(tripId);

        TripStatus current = TripStatus.of(trip.getStatus());
        if (!current.canTransitionTo(TripStatus.ACCEPTED)) {
            throw new BizException(409, "订单当前状态不可接单: " + current.getDesc());
        }

        Driver driver = driverMapper.selectById(driverId);
        if (driver == null) {
            throw new BizException(404, "司机不存在: " + driverId);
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

        log.info("接单成功 tripId={}, driverId={}", tripId, driverId);
        return tripMapper.selectById(tripId);
    }

    // =========================================================================
    // 行程推进
    // =========================================================================

    /** 司机到达上车点：ACCEPTED(2) → ARRIVED(3) */
    @Transactional(rollbackFor = Exception.class)
    public Trip arrive(Long tripId, Long driverId) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, driverId);
        return changeStatus(trip, TripStatus.ARRIVED, OPERATOR_DRIVER, driverId,
                "司机到达上车点", null);
    }

    /** 乘客上车，开始行程：ARRIVED(3) → IN_TRIP(4) */
    @Transactional(rollbackFor = Exception.class)
    public Trip start(Long tripId, Long driverId) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, driverId);
        return changeStatus(trip, TripStatus.IN_TRIP, OPERATOR_DRIVER, driverId,
                "乘客上车，开始行程",
                w -> w.set(Trip::getStartedAt, LocalDateTime.now()));
    }

    /**
     * 到达目的地：IN_TRIP(4) → COMPLETED(5)，同时算出实际费用。
     *
     * <p><b>这里必须释放 active_driver_id</b>：行程结束，司机理应立刻能接下一单。
     * 如果等到支付完成才释放，乘客拖着不付款，司机就被一直占着——
     * 现实中订单完成后长时间未支付是常态，所以释放点必须放在 finish，不能放在 pay。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip finish(Long tripId, FinishTripRequest req) {
        Trip trip = requireTrip(tripId);
        requireOwnDriver(trip, req.getDriverId());

        BigDecimal fare = calcFare(req.getDistanceM(), req.getDurationS());

        return changeStatus(trip, TripStatus.COMPLETED, OPERATOR_DRIVER, req.getDriverId(),
                "到达目的地，行程结束",
                w -> w.set(Trip::getFinishedAt, LocalDateTime.now())
                        .set(Trip::getActualDistanceM, req.getDistanceM())
                        .set(Trip::getActualDurationS, req.getDurationS())
                        .set(Trip::getActualFare, fare)
                        .set(Trip::getActiveDriverId, null));
    }

    /** 支付完成：COMPLETED(5) → PAID(6)，终态 */
    @Transactional(rollbackFor = Exception.class)
    public Trip pay(Long tripId) {
        Trip trip = requireTrip(tripId);
        return changeStatus(trip, TripStatus.PAID, OPERATOR_SYSTEM, null,
                "支付成功",
                w -> w.set(Trip::getPaidAt, LocalDateTime.now()));
    }

    /**
     * 取消：0/1/2/3 任一状态 → CANCELLED(7)，终态。
     *
     * <p><b>必须把 active_driver_id 置回 NULL</b>：它是「该司机正在服务哪一单」的标记，
     * 不释放的话这个司机会被唯一索引永久挡住，再也接不了新单。
     * 这也是为什么取消不能简单 set status —— null 值必须通过 wrapper 显式写入，
     * MyBatis-Plus 的实体更新会忽略 null 字段。
     */
    @Transactional(rollbackFor = Exception.class)
    public Trip cancel(Long tripId, CancelTripRequest req) {
        Trip trip = requireTrip(tripId);

        // 流水里必须记下具体是谁取消的：司机取消记司机ID，乘客取消记乘客ID。
        // 取消率是司机考核和服务分计算的核心指标，只记"司机取消"不记"哪个司机"，数据就是废的。
        Long operatorId = req.getCancelBy() == OPERATOR_DRIVER
                ? trip.getDriverId()
                : trip.getPassengerId();

        return changeStatus(trip, TripStatus.CANCELLED, req.getCancelBy(), operatorId,
                req.getReason() == null ? "取消订单" : req.getReason(),
                w -> w.set(Trip::getActiveDriverId, null)
                        .set(Trip::getCancelBy, req.getCancelBy())
                        .set(Trip::getCancelReason, req.getReason()));
    }

    // =========================================================================
    // 内部工具
    // =========================================================================

    /**
     * 纯状态推进的统一入口：校验白名单 → CAS 更新 → 写流水 → 返回最新订单。
     *
     * <p>{@code extraSets} 用来写各动作特有的字段（started_at、fare、cancel_reason 等），
     * 传 null 表示没有额外字段。用 Consumer 而不是让调用方自己拼 SQL，
     * 是为了保证「状态 + version + CAS 条件」这三样永远一致，不会被漏写。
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

        log.info("状态流转 tripId={}, {} -> {}", trip.getId(), from.getDesc(), to.getDesc());
        return tripMapper.selectById(trip.getId());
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

    /**
     * 阶段 1 计价：起步价 13 元含 3 公里 + 超出 2.5 元/公里 + 0.5 元/分钟。
     * 全程 BigDecimal，禁用 double —— 钱不能用浮点数算。
     */
    private BigDecimal calcFare(int distanceM, int durationS) {
        BigDecimal fare = BASE_FARE;

        if (distanceM > BASE_DISTANCE_M) {
            BigDecimal extraKm = BigDecimal.valueOf(distanceM - BASE_DISTANCE_M)
                    .divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP);
            fare = fare.add(extraKm.multiply(PER_KM_FARE));
        }

        BigDecimal minutes = BigDecimal.valueOf(durationS)
                .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);

        return fare.add(minutes.multiply(PER_MINUTE_FARE)).setScale(2, RoundingMode.HALF_UP);
    }

    private Trip requireTrip(Long tripId) {
        Trip trip = tripMapper.selectById(tripId);
        if (trip == null) {
            throw new BizException(404, "订单不存在: " + tripId);
        }
        return trip;
    }

    /** 校验操作者确实是这单的接单司机，防止别的司机推进别人的订单 */
    private void requireOwnDriver(Trip trip, Long driverId) {
        if (driverId == null) {
            throw new BizException(400, "司机ID不能为空");
        }
        if (!driverId.equals(trip.getDriverId())) {
            throw new BizException(403, "该订单不属于此司机，当前司机: " + trip.getDriverId());
        }
    }

    /**
     * 按 ID 查订单，不存在抛 404。
     * selectById 会被逻辑删除插件加工成 where id = ? and deleted = 0。
     */
    public Trip getById(Long id) {
        return requireTrip(id);
    }

    /** 查订单状态流水，按时间正序，用于排查「这单经历了什么」 */
    public List<TripStatusLog> listStatusLog(Long tripId) {
        requireTrip(tripId);
        return tripStatusLogMapper.selectList(
                Wrappers.<TripStatusLog>lambdaQuery()
                        .eq(TripStatusLog::getTripId, tripId)
                        .orderByAsc(TripStatusLog::getCreatedAt));
    }
}
