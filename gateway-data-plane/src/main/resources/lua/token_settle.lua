local key = KEYS[1]
local req = ARGV[1]
local actual = tonumber(ARGV[2])
local ttl = tonumber(ARGV[3])
local reservedAmount = tonumber(redis.call('HGET', key, 'r:' .. req) or '0')
local used = tonumber(redis.call('HGET', key, 'used') or '0')
local reserved = tonumber(redis.call('HGET', key, 'reserved') or '0')
if reservedAmount > 0 then
    redis.call('HDEL', key, 'r:' .. req)
    reserved = reserved - reservedAmount
    if reserved < 0 then reserved = 0 end
    used = used + actual
    redis.call('HSET', key, 'used', used, 'reserved', reserved)
end
redis.call('EXPIRE', key, ttl)
return {used, reserved}
