-- =============================================================================
-- CityFlow · ShardingSphere 分片验证（独立库，不影响现有 cf_trip）
-- -----------------------------------------------------------------------------
-- 路径 : docs/sql/05-sharding-tables.sql
-- 用法 : 可重复执行
--
-- 为什么单独建库 cf_trip_sd
--   分片改造要动数据源配置，一旦接进 trip 服务，dispatch_record /
--   trip_status_log / trip_event_log 三张非分片表也要配路由规则，
--   出错面太大。用一个独立库做验证，测完随时删掉，主链路一根毫毛不动。
--
-- 为什么表只留 3 个字段
--   验证目标是「路由是否正确」，不是「业务能不能跑」。
--   字段越少，插入越简单，干扰因素越少。
-- =============================================================================

CREATE DATABASE IF NOT EXISTS `cf_trip_sd`
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

USE `cf_trip_sd`;

-- 分片表：逻辑上是 trip，物理上是 trip_0 / trip_1
CREATE TABLE IF NOT EXISTS `trip_0` (
  `id`       BIGINT      NOT NULL COMMENT '订单ID（雪花）',
  `trip_no`  VARCHAR(64) NOT NULL COMMENT '业务单号',
  `city_id`  INT         NOT NULL COMMENT '城市ID',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表分片0';

CREATE TABLE IF NOT EXISTS `trip_1` (
  `id`       BIGINT      NOT NULL COMMENT '订单ID（雪花）',
  `trip_no`  VARCHAR(64) NOT NULL COMMENT '业务单号',
  `city_id`  INT         NOT NULL COMMENT '城市ID',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单表分片1';

-- 校验：两张表都应为 0 行
SELECT 'trip_0' AS tbl, COUNT(*) AS cnt FROM `trip_0`
UNION ALL
SELECT 'trip_1', COUNT(*) FROM `trip_1`;
