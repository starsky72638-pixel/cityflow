-- =============================================================================
-- CityFlow · 建库脚本
-- -----------------------------------------------------------------------------
-- 路径   : docs/sql/00-create-schemas.sql
-- 环境   : MySQL 8.0
-- 用法   : 新环境初始化时手动执行一次。全部语句带 IF NOT EXISTS，可重复执行。
-- 范围   : 只建 schema（库），不建表、不插数据。
--
-- 结构说明 —— 单实例 + 多 schema
--   一台 MySQL 容器 cf-mysql:3306 里放 7 个 schema，不是每个服务一台 MySQL。
--   服务之间靠 schema 边界隔离，不靠实例隔离：
--     · 有数据的 7 个服务，各连各的 schema，禁止跨库 JOIN
--     · location 服务不建 schema（位置只进 Redis + Kafka）
--     · gateway / notify / registry 无库，不连 MySQL
--   阶段 5 若要做权限隔离，给每个 schema 建独立账号、只授自己那个库。
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. 建 7 个 schema
--    统一 utf8mb4 + utf8mb4_0900_ai_ci（MySQL 8 默认排序规则，比 general_ci 快）
-- -----------------------------------------------------------------------------

-- 乘客：账号、实名、常用地址
CREATE DATABASE IF NOT EXISTS `cf_user`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 司机：资质、车辆、服务分、在线状态（在线状态主体在 Redis Bitmap）
CREATE DATABASE IF NOT EXISTS `cf_driver`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 行程订单：订单主表、行程记录、状态流水
CREATE DATABASE IF NOT EXISTS `cf_trip`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 派单：派单记录、派单尝试流水（强一致核心，唯一索引兜底防重复派单）
CREATE DATABASE IF NOT EXISTS `cf_dispatch`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 计价：计价规则、价格快照（规则读多写少，走缓存）
CREATE DATABASE IF NOT EXISTS `cf_pricing`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 支付：支付单、钱包流水、对账差异
CREATE DATABASE IF NOT EXISTS `cf_payment`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 风控：规则、命中记录、运营指标
CREATE DATABASE IF NOT EXISTS `cf_risk`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;


-- -----------------------------------------------------------------------------
-- 2. 开发账号（可选，推荐阶段 5 再做权限隔离时使用）
--    密码自己定，不要写进 Git。当前 application.yml 用的是 root，不建账号也能跑。
--    MySQL 8 的 GRANT 立即生效，不需要额外 FLUSH PRIVILEGES。
--    取消注释后把 '换成你的密码' 替换掉再执行。
-- -----------------------------------------------------------------------------

-- CREATE USER IF NOT EXISTS 'cf_dev'@'%' IDENTIFIED BY '换成你的密码';

-- GRANT ALL PRIVILEGES ON `cf_user`.*     TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_driver`.*   TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_trip`.*     TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_dispatch`.* TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_pricing`.*  TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_payment`.*  TO 'cf_dev'@'%';
-- GRANT ALL PRIVILEGES ON `cf_risk`.*     TO 'cf_dev'@'%';


-- -----------------------------------------------------------------------------
-- 3. 校验：应返回 7 行，且字符集全部是 utf8mb4 / utf8mb4_0900_ai_ci
--    注意 LIKE 里的下划线必须写成 \_ 转义，否则 _ 会当通配符，
--    将来出现 cfa_xxx 之类的库名也会被匹配进来。
-- -----------------------------------------------------------------------------

SELECT schema_name                      AS `schema`,
       default_character_set_name       AS `charset`,
       default_collation_name           AS `collation`
FROM information_schema.schemata
WHERE schema_name LIKE 'cf\_%'
ORDER BY schema_name;
