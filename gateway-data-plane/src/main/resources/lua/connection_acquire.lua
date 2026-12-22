local key = KEYS[1]
local conn = ARGV[1]
local now = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])
local staleBefore = tonumber(ARGV[4])
local ttl = tonumber(ARGV[5])
redis.call('ZREMRANGEBYSCORE', key, '-inf', staleBefore)
local count = redis.call('ZCARD', key)
if limit > 0 and count >= limit then
    return {0, count}
end
redis.call('ZADD', key, now, conn)
redis.call('EXPIRE', key, ttl)
return {1, count + 1}
