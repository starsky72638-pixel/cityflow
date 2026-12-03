-- =============================================================================
-- CityFlow · 阶段 2：把 driver 表迁到 cf_driver
-- -----------------------------------------------------------------------------
-- 路径 : docs/sql/02-migrate-driver.sql
-- 前置 : 已执行 01-stage1-tables.sql
-- 用法 : 可重复执行
--
-- 为什么是「复制」而不是「移动」
--   cf_trip.driver 保留不动，因为 cityflow-app（阶段 1 单体）还要用它。
--   阶段 2 全部验证通过、确定不再回退单体后，再执行文件末尾的清理语句。
--   现在就 DROP 的话，一旦新链路出问题，单体版本也跟着废了。
-- =============================================================================

-- 1. 建表：结构、索引、字符集全部从 cf_trip.driver 复制
CREATE TABLE IF NOT EXISTS `cf_driver`.`driver` LIKE `cf_trip`.`driver`;

-- 2. 迁数据：INSERT IGNORE 保证可重复执行
INSERT IGNORE INTO `cf_driver`.`driver` SELECT * FROM `cf_trip`.`driver`;

-- 3. 校验：应看到 10 行，其中 status=1 的有 7 个
SELECT COUNT(*) AS total FROM `cf_driver`.`driver`;
SELECT COUNT(*) AS online FROM `cf_driver`.`driver` WHERE `status` = 1;

-- 4. 校验索引是否一起复制过来了（uniq_phone / uniq_plate_no / idx_city_status）
SELECT index_name, non_unique, column_name
FROM information_schema.statistics
WHERE table_schema = 'cf_driver' AND table_name = 'driver'
ORDER BY index_name, seq_in_index;


-- -----------------------------------------------------------------------------
-- 5. 阶段 2 完成后的清理（默认注释，确认不再回退单体再执行）
--    注意：DROP 之后 cityflow-app 会因为查不到表而报错，那是预期行为
-- -----------------------------------------------------------------------------

-- DROP TABLE IF EXISTS `cf_trip`.`driver`;
