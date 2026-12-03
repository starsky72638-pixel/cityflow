-- =============================================================================
-- CityFlow · 阶段 2：pricing 服务建表 + 初始规则
-- -----------------------------------------------------------------------------
-- 路径 : docs/sql/03-pricing-rule.sql
-- 前置 : 已执行 00-create-schemas.sql
-- 用法 : 可重复执行
--
-- 为什么规则要进库
--   阶段 1 把 13.00 / 2.50 / 0.50 写死在 TripService 常量里，改价必须改代码、
--   重新编译、重启服务。调价是运营动作，不该走研发的发布流程。
--   进库之后，改一行 SQL 就生效。
-- =============================================================================

USE `cf_pricing`;


-- -----------------------------------------------------------------------------
-- 1. 计价规则表
--    uniq_city：一个城市只能有一条规则。
--    将来要做「历史版本」或「分时段计价」，需要把 uniq_city 改成
--    (city_id, enabled) 并允许存在多条停用记录，那是阶段 3 的事。
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `pricing_rule` (
  `id`              BIGINT        NOT NULL                COMMENT '主键',
  `city_id`         INT           NOT NULL                COMMENT '城市ID',
  `base_fare`       DECIMAL(12,2) NOT NULL                COMMENT '起步价（元）',
  `base_distance_m` INT           NOT NULL                COMMENT '起步价包含的里程（米）',
  `per_km_fare`     DECIMAL(12,2) NOT NULL                COMMENT '超出起步里程后每公里单价',
  `per_minute_fare` DECIMAL(12,2) NOT NULL                COMMENT '每分钟时长费',
  `enabled`         TINYINT       NOT NULL DEFAULT 1      COMMENT '1 启用 / 0 停用',
  `created_at`      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at`      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  `deleted`         TINYINT       NOT NULL DEFAULT 0      COMMENT '逻辑删除 0正常 1删除',
  `version`         INT           NOT NULL DEFAULT 0      COMMENT '乐观锁版本号',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uniq_city` (`city_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='计价规则';


-- -----------------------------------------------------------------------------
-- 2. 北京规则 —— 数值必须与阶段 1 的硬编码完全一致，
--    否则拆分前后的费用对不上，无法证明「行为没变」
-- -----------------------------------------------------------------------------

INSERT IGNORE INTO `pricing_rule`
    (`id`, `city_id`, `base_fare`, `base_distance_m`, `per_km_fare`, `per_minute_fare`, `enabled`)
VALUES
    (1, 1, 13.00, 3000, 2.50, 0.50, 1);


-- -----------------------------------------------------------------------------
-- 3. 校验
-- -----------------------------------------------------------------------------

SELECT `id`, `city_id`, `base_fare`, `base_distance_m`,
       `per_km_fare`, `per_minute_fare`, `enabled`
FROM `pricing_rule`;

-- 用 SQL 独立验算三个用例，结果必须与 Java 侧一致：
--   场景1 8500m / 1200s → 36.75
--   场景2 2000m /  600s → 18.00（未超起步里程，只有起步价 + 时长费）
--   场景3 3000m /    0s → 13.00（正好卡在起步里程边界）
SELECT
  13.00 + (8500 - 3000) / 1000 * 2.50 + 1200 / 60 * 0.50 AS `case1_expect_36.75`,
  13.00 + 600 / 60 * 0.50                                 AS `case2_expect_18.00`,
  13.00                                                    AS `case3_expect_13.00`;
