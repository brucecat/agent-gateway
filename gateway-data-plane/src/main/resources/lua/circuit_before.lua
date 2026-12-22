local stateKey = KEYS[1]
local halfOpenProbes = tonumber(ARGV[1])
local openSeconds = tonumber(ARGV[2])
local ttlSeconds = tonumber(ARGV[3])
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local state = redis.call('HGET', stateKey, 'state')
if not state or state == 'CLOSED' then
    return {0, 1, 0}
end
if state == 'OPEN' then
    local openUntil = tonumber(redis.call('HGET', stateKey, 'open_until') or '0')
    if now < openUntil then
        return {1, 0, openUntil - now}
    end
    redis.call('HSET', stateKey, 'state', 'HALF_OPEN', 'open_until', '0', 'probes', '0', 'probes_ok', '0')
    redis.call('EXPIRE', stateKey, ttlSeconds)
    state = 'HALF_OPEN'
end
if state == 'HALF_OPEN' then
    local probes = tonumber(redis.call('HGET', stateKey, 'probes') or '0')
    if probes >= halfOpenProbes then
        return {2, 0, 1000}
    end
    redis.call('HINCRBY', stateKey, 'probes', 1)
    redis.call('EXPIRE', stateKey, ttlSeconds)
    return {2, 1, 0}
end
return {0, 1, 0}
