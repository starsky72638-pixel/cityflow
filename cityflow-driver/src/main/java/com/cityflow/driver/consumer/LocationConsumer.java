package com.cityflow.driver.consumer;

import com.cityflow.driver.dto.LocationReportPayload;
import com.cityflow.driver.service.LocationIngestService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 位置消息消费者：把队列里的位置真正写进 Redis GEO + MySQL 轨迹表。
 *
 * <p><b>批量消费（本轮优化）：</b>
 * 之前每条消息一次 {@code SELECT 司机 + INSERT + 提交}，实测只有 458 条/秒，
 * 34 万条积压要 12 分钟才能消化。改成批量后，一批（最多 500 条）共用
 * 1 次 SELECT、每城市 1 次 GEOADD、1 次多行 INSERT、1 次提交。
 *
 * <p>要让 {@code List<ConsumerRecord>} 这种签名生效，必须把
 * {@code spring.kafka.listener.type} 设成 {@code batch}（见 application.yml）。
 * 不设的话容器仍按单条模式调用，签名对不上会直接报错。
 *
 * <p>concurrency = 3 与 topic 的 3 个分区对齐——一个分区只能被同组内一个消费者占用，
 * 第四次加线程只会空闲。注意：分区数才是并行度的真正上限。
 *
 * <p><b>这里就是「峰」被削掉的地方：</b>入口能打进来 1 万多 TPS，
 * 消费者按自己的节奏匀速写库，差额堆在 Kafka 里（lag 上涨）。
 * 用户侧完全感知不到——他们早就拿到 202 了。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocationConsumer {

    private final ObjectMapper objectMapper;
    private final LocationIngestService ingestService;

    private final AtomicLong counter = new AtomicLong();

    @KafkaListener(topics = "driver-location", groupId = "cg-location-archive", concurrency = "3")
    public void onMessage(List<ConsumerRecord<String, String>> records) {
        if (records == null || records.isEmpty()) {
            return;
        }

        // 单条解析失败只丢这一条，不能让整批陪葬
        List<LocationReportPayload> batch = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            try {
                batch.add(objectMapper.readValue(record.value(), LocationReportPayload.class));
            } catch (Exception e) {
                log.error("位置消息解析失败，跳过 value={}", record.value(), e);
            }
        }
        if (batch.isEmpty()) {
            return;
        }

        try {
            ingestService.ingestBatch(batch);
        } catch (RuntimeException e) {
            // 整批失败交给容器重投。轨迹表有唯一索引 + INSERT IGNORE，
            // 重放已写入的行会被静默跳过，不会产生重复数据。
            log.error("批量落地失败，本批 {} 条将被重投", batch.size(), e);
            throw e;
        }

        long n = counter.addAndGet(batch.size());
        // 每跨过 5000 条的整数倍打一行，避免日志本身成为瓶颈
        if (n / 5000 > (n - batch.size()) / 5000) {
            log.info("轨迹已归档 {} 条（本批 {} 条，partition={}）",
                    n, batch.size(), records.get(0).partition());
        }
    }
}
