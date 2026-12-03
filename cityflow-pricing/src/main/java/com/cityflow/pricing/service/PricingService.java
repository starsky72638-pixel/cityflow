package com.cityflow.pricing.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cityflow.pricing.dto.QuoteRequest;
import com.cityflow.pricing.dto.QuoteResult;
import com.cityflow.pricing.entity.PricingRule;
import com.cityflow.pricing.exception.BizException;
import com.cityflow.pricing.mapper.PricingRuleMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 计价服务。
 *
 * <p>算法本身和阶段 1 硬编码的那份完全一致，只是规则从常量变成了数据库里的一行。
 * 这是一个纯粹的计算服务：无状态、无副作用、可重复调用——所以它天然适合放在事务外、
 * 也天然适合被重试。这一点在阶段 5 做熔断重试时会用上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingService {

    private final PricingRuleMapper pricingRuleMapper;

    /**
     * StringRedisTemplate 而不是 RedisTemplate：
     * 默认的 RedisTemplate 用 JDK 序列化，key 在 redis-cli 里会显示成
     * \xac\xed\x00\x05t\x00... 这种乱码，运维时根本没法看。
     * StringRedisTemplate 的 key 和 value 都是 UTF-8 字符串，肉眼可读。
     */
    private final StringRedisTemplate redisTemplate;

    /** Spring Boot 自动配置的 ObjectMapper，已注册 JavaTimeModule，能处理 LocalDateTime */
    private final ObjectMapper objectMapper;

    private static final String RULE_KEY_PREFIX = "cf:pricing:rule:";

    /**
     * 空值标记。查不到规则时缓存这个字符串，而不是什么都不存。
     *
     * <p>这是防「缓存穿透」的标准做法：如果查不到就不缓存，那么每次请求一个
     * 不存在的 cityId（比如恶意刷 cityId=999999）都会穿透缓存直打 MySQL。
     * 缓存一个短 TTL 的空值，能把这个攻击面挡掉。
     */
    private static final String NULL_MARKER = "__NULL__";

    /** 规则正常 TTL，5 分钟。改价后最多 5 分钟生效 */
    private static final long RULE_TTL_SECONDS = 300;

    /** TTL 随机抖动上限，防「缓存雪崩」——多个 key 同时过期会一起打到库上 */
    private static final int TTL_JITTER_SECONDS = 60;

    /** 空值 TTL，60 秒。比正常 TTL 短，因为规则可能刚被补上 */
    private static final long NULL_TTL_SECONDS = 60;

    /**
     * 计算费用。
     *
     * <p>规则从缓存取，不再每次查库——这是「算钱」这个高频操作最直接的优化。
     */
    public QuoteResult quote(QuoteRequest req) {
        PricingRule rule = getRule(req.getCityId());
        return calculate(rule, req.getDistanceM(), req.getDurationS());
    }

    /**
     * 取计价规则，Cache Aside（旁路缓存）模式：
     * <ol>
     *   <li>先读缓存，命中就返回</li>
     *   <li>未命中读数据库</li>
     *   <li>把结果写回缓存</li>
     * </ol>
     *
     * <p>为什么写库时是「删缓存」而不是「更新缓存」：
     * 两个并发的写请求可能以错误顺序更新缓存（A 先写库、B 后写库，
     * 但 B 先更新缓存、A 后更新），缓存里就会留下旧值。
     * 删除是幂等的，下次读自然回填，不会有顺序问题。
     *
     * <p>本项目目前改价是直接改 SQL（运维动作），没有走接口，
     * 所以暂时没有「写后删缓存」的代码。将来加改价接口时，
     * 必须在那个接口里 delete 掉对应 key，否则最长 5 分钟读到旧价。
     */
    private PricingRule getRule(Integer cityId) {

        String key = RULE_KEY_PREFIX + cityId;

        String cached = redisTemplate.opsForValue().get(key);

        if (NULL_MARKER.equals(cached)) {
            log.debug("命中空值缓存，跳过数据库 cityId={}", cityId);
            throw new BizException(404, "该城市未配置计价规则: cityId=" + cityId);
        }

        if (cached != null) {
            try {
                log.debug("命中规则缓存 cityId={}", cityId);
                return objectMapper.readValue(cached, PricingRule.class);
            } catch (Exception e) {
                // 缓存里的 JSON 与当前实体对不上（比如刚改过字段、加过字段）。
                // 不删的话这个 key 会一直反序列化失败，表现为「缓存一命中就 500」，
                // 而且 TTL 没到之前不会自愈。删掉让它重新加载。
                log.warn("规则缓存反序列化失败，删除后重建 cityId={}", cityId, e);
                redisTemplate.delete(key);
            }
        }

        PricingRule rule = pricingRuleMapper.selectOne(
                Wrappers.<PricingRule>lambdaQuery()
                        .eq(PricingRule::getCityId, cityId)
                        .eq(PricingRule::getEnabled, 1));

        if (rule == null) {
            // 缓存空值，TTL 60 秒，挡住对不存在城市的高频请求
            redisTemplate.opsForValue()
                    .set(key, NULL_MARKER, Duration.ofSeconds(NULL_TTL_SECONDS));
            throw new BizException(404, "该城市未配置计价规则: cityId=" + cityId);
        }

        try {
            String json = objectMapper.writeValueAsString(rule);
            long ttl = RULE_TTL_SECONDS + ThreadLocalRandom.current().nextInt(TTL_JITTER_SECONDS);
            redisTemplate.opsForValue().set(key, json, Duration.ofSeconds(ttl));
            log.debug("规则写入缓存 cityId={}, ttl={}s", cityId, ttl);
        } catch (Exception e) {
            // 写缓存失败不影响本次计算：缓存是优化，不是依赖。
            // 这类「降级后仍能正确工作」的设计，是缓存能放心用的前提。
            log.warn("规则写入缓存失败，本次直接返回数据库结果 cityId={}", cityId, e);
        }

        return rule;
    }

    /**
     * 起步价 + 超出里程费 + 时长费。
     *
     * <p>全程 BigDecimal，禁用 double：钱用浮点数算会出现 36.750000000000004 这种结果，
     * 累加之后误差会放大到分。
     *
     * <p>三处 setScale(2, HALF_UP) 不能省。不设的话，明细项可能是
     * 13.7500 和 10.0000，虽然合计仍对，但前端展示和后续比较会出现不一致。
     */
    private QuoteResult calculate(PricingRule rule, int distanceM, int durationS) {

        BigDecimal distanceFare = BigDecimal.ZERO;

        if (distanceM > rule.getBaseDistanceM()) {
            BigDecimal extraKm = BigDecimal.valueOf(distanceM - rule.getBaseDistanceM())
                    .divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP);
            distanceFare = extraKm.multiply(rule.getPerKmFare());
        }

        BigDecimal minutes = BigDecimal.valueOf(durationS)
                .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
        BigDecimal timeFare = minutes.multiply(rule.getPerMinuteFare());

        BigDecimal baseFare = rule.getBaseFare().setScale(2, RoundingMode.HALF_UP);
        distanceFare = distanceFare.setScale(2, RoundingMode.HALF_UP);
        timeFare = timeFare.setScale(2, RoundingMode.HALF_UP);

        BigDecimal totalFare = baseFare.add(distanceFare).add(timeFare)
                .setScale(2, RoundingMode.HALF_UP);

        log.debug("计价 ruleId={}, distance={}m, duration={}s => base={}, distance={}, time={}, total={}",
                rule.getId(), distanceM, durationS, baseFare, distanceFare, timeFare, totalFare);

        return new QuoteResult(rule.getId(), baseFare, distanceFare, timeFare, totalFare);
    }
}
