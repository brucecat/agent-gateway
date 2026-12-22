local key = KEYS[1]
local limit = tonumber(ARGV[1])
local amount = tonumber(ARGV[2])
local req = ARGV[3]
local ttl = tonumber(ARGV[4])
local used = tonumber(redis.call('HGET', key, 'used') or '0')
local reserved = tonumber(redis.call('HGET', key, 'reserved') or '0')
local existing = redis.call('HGET', key, 'r:' .. req)
if existing then
    return {1, used, reserved, tonumber(existing)}
end
if limit > 0 and used + reserved + amount > limit then
    return {0, used, reserved, 0}
end
redis.call('HINCRBY', key, 'reserved', amount)
redis.call('HSET', key, 'r:' .. req, amount)
redis.call('EXPIRE', key, ttl)
return {1, used, reserved + amount, amount}
