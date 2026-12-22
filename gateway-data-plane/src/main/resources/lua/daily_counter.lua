local key = KEYS[1]
local limit = tonumber(ARGV[1])
local ttl = tonumber(ARGV[2])
local used = tonumber(redis.call('GET', key) or '0')
if limit > 0 and used >= limit then
    return {0, used}
end
used = redis.call('INCR', key)
redis.call('EXPIRE', key, ttl)
return {1, used}
