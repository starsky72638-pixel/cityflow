-- =============================================================================
-- CityFlow · 阶段 1 单体建表脚本
-- -----------------------------------------------------------------------------
-- 路径 : docs/sql/01-stage1-tables.sql
-- 前置 : 已执行 00-create-schemas.sql
-- 库   : cf_trip
-- 用法 : 可重复执行（全部 CREATE TABLE IF NOT EXISTS）
--
-- 为什么 5 张表都建在 cf_trip 里？
--   阶段 1 是单体应用，只有一个数据源，所以 driver / passenger 暂时也放这里。
--   阶段 2 拆服务时：driver 迁到 cf_driver，passenger 迁到 cf_user，
--   trip / trip_status_log / dispatch_record 留在 cf_trip。
--   迁移动作本身就是阶段 2 的任务，这里提前拆反而会逼你阶段 1 就上多数据源。
--
-- 统一约定（见 00-infra-setup-plan.md §4.5）
--   主键 BIGINT 雪花、时间 DATETIME(3)、金额 DECIMAL(12,2)、状态 TINYINT
--   通用字段 created_at / updated_at / deleted / version
-- =============================================================================

USE cf_trip;


-- -----------------------------------------------------------------------------
-- 1. trip —— 订单主表
--
-- active_driver_id 是这张表最关键的一列，也是「防重复接单」的数据库兜底：
--   司机接单成功 -> 写入 driver_id；订单取消/完成 -> 置回 NULL
--   配 UNIQUE KEY (active_driver_id) 后，同一司机无法同时持有两张活跃订单。
--   MySQL 唯一索引对多个 NULL 不生效，所以未接单订单（NULL）互不冲突。
--   这条约束 + Redis Lua 抢占 + 状态机校验 = 三道防线，压测时重复接单数必须为 0。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `trip` (
  `id`                   BIGINT        NOT NULL                  COMMENT '订单ID，雪花算法生成',
  `trip_no`              VARCHAR(32)   NOT NULL                  COMMENT '业务单号，T + yyyyMMdd + 6位序列，对外展示',
  `passenger_id`         BIGINT        NOT NULL                  COMMENT '乘客ID',
  `driver_id`            BIGINT        NULL     DEFAULT NULL     COMMENT '接单司机ID，未接单为 NULL',
  `active_driver_id`     BIGINT        NULL     DEFAULT NULL     COMMENT '【防重复接单】接单时=driver_id，取消/完成置 NULL，唯一索引约束',
  `city_id`              INT           NOT NULL                  COMMENT '城市ID，未来分片键，所有查询必须带',
  `status`               TINYINT       NOT NULL DEFAULT 0        COMMENT '0待派单 1派单中 2已接单 3已到达 4行程中 5已完成 6已支付 7已取消',
  `origin_lng`           DECIMAL(10,6) NOT NULL                  COMMENT '上车点经度',
  `origin_lat`           DECIMAL(10,6) NOT NULL                  COMMENT '上车点纬度',
  `origin_address`       VARCHAR(200)  NOT NULL                  COMMENT '上车点地址',
  `dest_lng`             DECIMAL(10,6) NOT NULL                  COMMENT '目的地经度',
  `dest_lat`             DECIMAL(10,6) NOT NULL                  COMMENT '目的地纬度',
  `dest_address`         VARCHAR(200)  NOT NULL                  COMMENT '目的地地址',
  `estimated_distance_m` INT           NULL                      COMMENT '预估距离（米）',
  `estimated_duration_s` INT           NULL                      COMMENT '预估时长（秒）',
  `estimated_fare`       DECIMAL(12,2) NULL                      COMMENT '预估费用，下单时锁定快照',
  `actual_distance_m`    INT           NULL                      COMMENT '实际距离（米），行程结束写入',
  `actual_duration_s`    INT           NULL                      COMMENT '实际时长（秒）',
  `actual_fare`          DECIMAL(12,2) NULL                      COMMENT '实际费用，支付依据',
  `dispatch_attempt`     INT           NOT NULL DEFAULT 0        COMMENT '已派单次数，超阈值转取消',
  `cancel_by`            TINYINT       NULL                      COMMENT '取消方 1乘客 2司机 3系统超时',
  `cancel_reason`        VARCHAR(200)  NULL                      COMMENT '取消原因',
  `accepted_at`          DATETIME(3)   NULL                      COMMENT '接单时间',
  `started_at`           DATETIME(3)   NULL                      COMMENT '上车时间',
  `finished_at`          DATETIME(3)   NULL                      COMMENT '到达目的地时间',
  `paid_at`              DATETIME(3)   NULL                      COMMENT '支付完成时间',
  `created_at`           DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)                    COMMENT '创建时间',
  `updated_at`           DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  `deleted`              TINYINT       NOT NULL DEFAULT 0        COMMENT '逻辑删除 0正常 1删除',
  `version`              INT           NOT NULL DEFAULT 0        COMMENT '乐观锁版本号',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_trip_no`        (`trip_no`),
  UNIQUE KEY `uniq_active_driver`  (`active_driver_id`),
  KEY `idx_passenger_created` (`passenger_id`, `created_at`),
  KEY `idx_driver_status`     (`driver_id`, `status`),
  KEY `idx_city_status_created` (`city_id`, `status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='行程订单主表';


-- -----------------------------------------------------------------------------
-- 2. trip_status_log —— 状态流水
--    每一次状态变更都记一条，只增不改。排查「这单为什么卡住了」全靠它。
--    阶段 1 就在这里写，阶段 4 接 Kafka 后同一份数据同时投事件。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `trip_status_log` (
  `id`            BIGINT       NOT NULL                COMMENT '主键，雪花',
  `trip_id`       BIGINT       NOT NULL                COMMENT '订单ID',
  `from_status`   TINYINT      NOT NULL                COMMENT '变更前状态',
  `to_status`     TINYINT      NOT NULL                COMMENT '变更后状态',
  `operator_type` TINYINT      NOT NULL                COMMENT '操作方 1乘客 2司机 3系统',
  `operator_id`   BIGINT       NULL                    COMMENT '操作方ID，系统操作为 NULL',
  `remark`        VARCHAR(200) NULL                    COMMENT '备注 / 取消原因',
  `created_at`    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发生时间',
  PRIMARY KEY (`id`),
  KEY `idx_trip_created` (`trip_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='订单状态变更流水';


-- -----------------------------------------------------------------------------
-- 3. dispatch_record —— 派单尝试流水
--    一单可能派给多个司机，每次尝试一条记录。
--    uniq_trip_driver 保证「同一单不会重复派给同一司机」，防重派第二道防线。
--    idx_status_expire 供超时扫描使用：找 status=0 且 expire_at < now 的记录。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `dispatch_record` (
  `id`           BIGINT        NOT NULL                COMMENT '主键，雪花',
  `trip_id`      BIGINT        NOT NULL                COMMENT '订单ID',
  `driver_id`    BIGINT        NOT NULL                COMMENT '被派单司机ID',
  `attempt_no`   INT           NOT NULL                COMMENT '第几次派单尝试，从 1 开始',
  `status`       TINYINT       NOT NULL DEFAULT 0      COMMENT '0已推送 1已接单 2已拒绝 3已超时 4已取消',
  `score`        DECIMAL(10,4) NULL                    COMMENT '派单得分（距离/服务分/空闲时长加权）',
  `distance_m`   INT           NULL                    COMMENT '司机到上车点直线距离（米）',
  `expire_at`    DATETIME(3)   NOT NULL                COMMENT '本次派单超时时间，到点未接单转重派',
  `responded_at` DATETIME(3)   NULL                    COMMENT '司机响应时间',
  `created_at`   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '推送时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_trip_driver`  (`trip_id`, `driver_id`),
  KEY `idx_driver_expire`  (`driver_id`, `expire_at`),
  KEY `idx_status_expire`  (`status`, `expire_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='派单尝试流水';


-- -----------------------------------------------------------------------------
-- 4. driver —— 司机（阶段 1 简版，阶段 2 迁到 cf_driver）
--    注意：status 只表示持久化的业务状态。
--    「此刻是否在线」的权威值是 Redis Bitmap，不查这张表。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `driver` (
  `id`            BIGINT       NOT NULL                COMMENT '司机ID，雪花',
  `name`          VARCHAR(50)  NOT NULL                COMMENT '姓名',
  `phone`         VARCHAR(20)  NOT NULL                COMMENT '手机号',
  `plate_no`      VARCHAR(20)  NOT NULL                COMMENT '车牌号',
  `car_model`     VARCHAR(50)  NULL                    COMMENT '车型',
  `city_id`       INT          NOT NULL                COMMENT '所属城市',
  `status`        TINYINT      NOT NULL DEFAULT 0      COMMENT '0离线 1空闲 2服务中',
  `service_score` DECIMAL(3,2) NOT NULL DEFAULT 5.00   COMMENT '服务分 0.00-5.00，派单权重之一',
  `created_at`    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at`    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  `deleted`       TINYINT      NOT NULL DEFAULT 0      COMMENT '逻辑删除 0正常 1删除',
  `version`       INT          NOT NULL DEFAULT 0      COMMENT '乐观锁版本号',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_phone`    (`phone`),
  UNIQUE KEY `uniq_plate_no` (`plate_no`),
  KEY `idx_city_status` (`city_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='司机（阶段1简版）';


-- -----------------------------------------------------------------------------
-- 5. passenger —— 乘客（阶段 1 简版，阶段 2 迁到 cf_user）
--    实名信息、常用地址等阶段 2 再补，阶段 1 只要能下单就行。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `passenger` (
  `id`         BIGINT      NOT NULL                COMMENT '乘客ID，雪花',
  `name`       VARCHAR(50) NOT NULL                COMMENT '昵称',
  `phone`      VARCHAR(20) NOT NULL                COMMENT '手机号',
  `city_id`    INT         NOT NULL                COMMENT '常用城市',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  `deleted`    TINYINT     NOT NULL DEFAULT 0      COMMENT '逻辑删除 0正常 1删除',
  `version`    INT         NOT NULL DEFAULT 0      COMMENT '乐观锁版本号',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_phone` (`phone`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='乘客（阶段1简版）';


-- -----------------------------------------------------------------------------
-- 6. 校验：应返回 5 行，且每张表都是 InnoDB / utf8mb4
-- -----------------------------------------------------------------------------

SELECT table_name     AS `table`,
       engine         AS `engine`,
       table_collation AS `collation`,
       table_comment  AS `comment`
FROM information_schema.tables
WHERE table_schema = 'cf_trip'
ORDER BY table_name;
