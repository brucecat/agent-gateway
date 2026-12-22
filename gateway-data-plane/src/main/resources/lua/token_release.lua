local key = KEYS[1]
local req = ARGV[1]
local ttl = tonumber(ARGV[2])
local reservedAmount = tonumber(redis.call('HGET', key, 'r:' .. req) or '0')
local used = tonumber(redis.call('HGET', key, 'used') or '0')
local reserved = tonumber(redis.call('HGET', key, 'reserved') or '0')
if reservedAmount > 0 then
    redis.call('HDEL', key, 'r:' .. req)
    reserved = reserved - reservedAmount
    if reserved < 0 then reserved = 0 end
    redis.call('HSET', key, 'reserved', reserved)
end
redis.call('EXPIRE', key, ttl)
return {used, reserved}
