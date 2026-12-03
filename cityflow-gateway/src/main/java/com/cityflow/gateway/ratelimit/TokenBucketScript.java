package com.cityflow.gateway.ratelimit;

/**
 * 令牌桶的 Lua 脚本。
 *
 * <p><b>为什么限流必须用 Lua，不能在 Java 里「读令牌 → 判断 → 写回」：</b>
 * 那三步是三个独立的 Redis 命令，两个并发请求会读到同一个剩余令牌数，
 * 各自判断「还有 1 个，放行」，实际却放过去两个——并发越高漏得越狠。
 * Lua 在 Redis 里是单线程原子执行的，读-判断-写一次完成，天然没有竞态。
 *
 * <p><b>参数：</b>
 * <pre>
 * KEYS[1] = 令牌数 key
 * KEYS[2] = 上次刷新时间 key（秒，带小数）
 * ARGV[1] = replenishRate  每秒补充令牌数
 * ARGV[2] = burstCapacity  桶容量
 * ARGV[3] = 当前时间（秒，带小数）
 * ARGV[4] = requestedTokens 本次要消耗的令牌数
 * 返回 1 = 放行，0 = 拒绝
 * </pre>
 *
 * <p><b>为什么时间用「秒 + 小数」而不是毫秒整数：</b>补令牌的公式是
 * {@code delta * rate}，delta 用秒算出来直接就是令牌数，不用再除 1000，
 * 少一次换算就少一处精度损失。
 */
public final class TokenBucketScript {

    private TokenBucketScript() {
    }

    public static final String LUA = """
            local tokens_key = KEYS[1]
            local ts_key = KEYS[2]
            local rate = tonumber(ARGV[1])
            local capacity = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local requested = tonumber(ARGV[4])

            local last_tokens = tonumber(redis.call('get', tokens_key))
            if last_tokens == nil then
              last_tokens = capacity
            end

            local last_ts = tonumber(redis.call('get', ts_key))
            if last_ts == nil then
              last_ts = now
            end

            -- 按流逝的时间补令牌，但不能超过桶容量
            local delta = math.max(0, now - last_ts)
            local filled = math.min(capacity, last_tokens + delta * rate)

            local allowed = 0
            if filled >= requested then
              allowed = 1
              filled = filled - requested
            end

            -- TTL 不能短于「桶装满所需时间」，否则桶还没补满就被重置成满的，限流会变松。
            -- 下限 60 秒纯粹为了排查：4 秒的 key 手工执行一条 redis-cli 就过期了，
            -- 根本确认不了限流到底有没有跑。60 秒不影响限流精度（补满只要 2 秒）。
            local ttl = math.max(60, math.ceil(capacity / rate) * 2)
            redis.call('setex', tokens_key, ttl, filled)
            redis.call('setex', ts_key, ttl, now)

            return allowed
            """;
}
