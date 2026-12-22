local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refillPerSecond = tonumber(ARGV[2])
local ttlSeconds = tonumber(ARGV[3])

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local data = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(data[1])
local last = tonumber(data[2])
if tokens == nil then
    tokens = capacity
    last = now
end
if now > last then
    tokens = math.min(capacity, tokens + (now - last) * refillPerSecond / 1000)
    last = now
end
if tokens >= 1 then
    tokens = tokens - 1
    redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(last))
    redis.call('EXPIRE', key, ttlSeconds)
    return {1, math.floor(tokens), 0}
end
local retryMs = 0
if refillPerSecond > 0 then
    retryMs = math.ceil((1 - tokens) * 1000 / refillPerSecond)
end
return {0, 0, retryMs}
