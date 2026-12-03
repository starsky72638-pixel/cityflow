-- =============================================================================
-- 司机轨迹存档表
-- -----------------------------------------------------------------------------
-- 背景：司机位置实时值在 Redis GEO（派单要用，必须毫秒级可查），
--       但 GEO 只保留「最新一个位置」，没有历史。要支持「查某人某天的行驶路线」，
--       必须另外落一份。
--
-- 为什么这张表是「削峰的靶子」：
--   司机每 5 秒上报一次，单城市 1 万司机 = 2000 TPS；
--   如果把 INSERT 放在请求线程里同步做，MySQL 单表 append 大约只能吃几千每秒，
--   再高就跑不动了。这就是需要把写库从用户请求链路上挪走的真实理由。
--
-- 设计要点：
--   1) 纯 append，不做 UPDATE —— 轨迹是不可变事实，append-only 对 InnoDB 最友好
--   2) 不带 deleted/version —— 不需要逻辑删除和乐观锁，少两个字段少两次判断
--   3) 唯一索引 (driver_id, reported_at) —— 两个作用：
--      a. 查「某司机某段时间的轨迹」走这个索引
--      b. 【幂等兜底】消费者改为批量提交后，一批失败会整批重放，
--         没有唯一约束就会插入重复行。配合 INSERT IGNORE 实现天然幂等。
-- =============================================================================

USE cf_driver;

CREATE TABLE IF NOT EXISTS driver_location_track (
    id          BIGINT         NOT NULL COMMENT '主键（雪花ID）',
    driver_id   BIGINT         NOT NULL COMMENT '司机ID',
    lng         DECIMAL(10, 6) NOT NULL COMMENT '经度',
    lat         DECIMAL(10, 6) NOT NULL COMMENT '纬度',
    reported_at DATETIME(3)    NOT NULL COMMENT '司机上报时刻',
    created_at  DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入库时刻（异步消费时与 reported_at 的差值即队列延迟）',
    PRIMARY KEY (id),
    UNIQUE KEY uniq_driver_time (driver_id, reported_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '司机位置轨迹存档';

-- -----------------------------------------------------------------------------
-- 如果表已经建过（之前是普通索引 idx_driver_time），执行下面这段改成唯一索引
-- -----------------------------------------------------------------------------
-- ALTER TABLE driver_location_track DROP INDEX idx_driver_time;
-- ALTER TABLE driver_location_track ADD UNIQUE KEY uniq_driver_time (driver_id, reported_at);

-- 验证
SELECT COUNT(*) AS current_rows FROM cf_driver.driver_location_track;
SHOW INDEX FROM cf_driver.driver_location_track;
