local requests = tonumber(redis.call('GET', KEYS[1]) or '0')
local vals = redis.call('HMGET', KEYS[2], 'used', 'reserved')
local used = tonumber(vals[1] or '0')
local reserved = tonumber(vals[2] or '0')
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', ARGV[1])
local active = redis.call('ZCARD', KEYS[3])
return {requests, used, reserved, active}
