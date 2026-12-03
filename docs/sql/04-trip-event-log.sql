-- =============================================================================
-- CityFlow · 阶段 4：订单事件消费记录表（审计 + 幂等）
-- -----------------------------------------------------------------------------
-- 路径 : docs/sql/04-trip-event-log.sql
-- 前置 : 已执行 01-stage1-tables.sql
-- 用法 : 可重复执行
--
-- 这张表同时承担两个职责：
--   1. 审计：记录每条事件被哪个消费组、在什么时候消费了
--   2. 幂等：靠 (event_id, consumer_group) 唯一索引挡住重复消费
--
-- 为什么唯一索引是两列而不是 event_id 一列
--   不同的消费组各收一份全量消息。如果只对 event_id 建唯一索引，
--   第二个组消费同一条消息时会直接冲突报错，等于不同组不能共表。
--   加上 consumer_group 之后，每个组各有一行，互不干扰。
-- =============================================================================

USE `cf_trip`;

CREATE TABLE IF NOT EXISTS `trip_event_log` (
  `id`             BIGINT       NOT NULL                COMMENT '主键',
  `event_id`       VARCHAR(64)  NOT NULL                COMMENT '事件唯一ID（来自消息体），幂等键',
  `event_type`     VARCHAR(64)  NOT NULL                COMMENT '事件类型，如 trip.accepted',
  `trip_id`        BIGINT       NOT NULL                COMMENT '订单ID',
  `trip_no`        VARCHAR(64)           DEFAULT NULL   COMMENT '业务单号',
  `from_status`    TINYINT               DEFAULT NULL   COMMENT '变更前状态',
  `to_status`      TINYINT               DEFAULT NULL   COMMENT '变更后状态',
  `operator_type`  TINYINT               DEFAULT NULL   COMMENT '操作方 1乘客 2司机 3系统',
  `operator_id`    BIGINT                DEFAULT NULL   COMMENT '操作方ID',
  `consumer_group` VARCHAR(64)  NOT NULL                COMMENT '消费组名，区分不同业务方',
  `payload`        JSON                  DEFAULT NULL   COMMENT '原始消息全文，便于追溯',
  `occurred_at`    DATETIME(3)           DEFAULT NULL   COMMENT '事件发生时间（业务时间）',
  `consumed_at`    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '消费时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_event_group` (`event_id`, `consumer_group`),
  KEY `idx_trip` (`trip_id`),
  KEY `idx_type_time` (`event_type`, `consumed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='订单事件消费记录（审计+幂等）';

-- 校验
SELECT COUNT(*) AS current_rows FROM `trip_event_log`;
