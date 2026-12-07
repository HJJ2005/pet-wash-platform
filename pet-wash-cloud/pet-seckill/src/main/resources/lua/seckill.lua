-- ============================================================
-- 秒杀原子扣减脚本（一次 Redis 往返完成五道校验 + 扣减）
--
-- 为什么必须是 Lua：
--   如果用 Java 发多条命令（SISMEMBER / GET / DECR），命令之间会插进别的请求：
--
--     线程A: GET stock = 1     ← 读到还有 1 件
--     线程B: GET stock = 1     ← 也读到 1 件
--     线程A: DECR → 0
--     线程B: DECR → -1         ← 超卖！100 张券卖出 101 张
--
--   Redis 执行 Lua 是单线程、不可打断的，整段等价于一条命令，
--   所以「判断」和「扣减」之间不可能被插入。
--
-- KEYS[1] = seckill:stock:{couponId}   库存余量（String）
-- KEYS[2] = seckill:order:{couponId}   已抢到的 userId 集合（Set）
-- KEYS[3] = seckill:coupon:{couponId}  券信息（Hash: startTime/endTime/status）
-- ARGV[1] = userId
-- ARGV[2] = 当前时间戳（毫秒）
--
-- 返回值（负数表示被拦下的原因）：
--    1  抢购成功
--    0  已售罄
--   -1  该用户已抢过（一人一单）
--   -2  未预热 / 活动不存在
--   -3  活动已下架
--   -4  活动未开始
--   -5  活动已结束
-- ============================================================

local stockKey   = KEYS[1]
local userSetKey = KEYS[2]
local infoKey    = KEYS[3]
local userId     = ARGV[1]
local now        = tonumber(ARGV[2])

-- ① 券信息：未预热直接拒，不落到数据库去查
local info = redis.call('HMGET', infoKey, 'startTime', 'endTime', 'status')
local startTime = tonumber(info[1])
local endTime   = tonumber(info[2])
local status    = tonumber(info[3])

if not startTime or not endTime then
    return -2
end

-- ② 活动状态
if status ~= 1 then
    return -3
end

-- ③ 时间窗口：用客户端时间戳判断，避免服务端和 Redis 时区不一致
if now < startTime then
    return -4
end
if now > endTime then
    return -5
end

-- ④ 库存 key 必须存在（预热过）
local stock = redis.call('GET', stockKey)
if not stock then
    return -2
end

-- ⑤ 一人一单：先判重复再判库存。
--    如果用户已经抢到过，即使此刻已售罄，也应该告诉他「你已经抢过了」，
--    而不是「卖完了」—— 提示要准确。
if redis.call('SISMEMBER', userSetKey, userId) == 1 then
    return -1
end

if tonumber(stock) <= 0 then
    return 0
end

-- 走到这里一定可以扣：活动在窗口内、库存 > 0、该用户没抢过
redis.call('DECR', stockKey)
redis.call('SADD', userSetKey, userId)

return 1
