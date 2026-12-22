local stateKey = KEYS[1]
local okKey = KEYS[2]
local failKey = KEYS[3]
local success = tonumber(ARGV[1])
local windowMs = tonumber(ARGV[2])
local minRequests = tonumber(ARGV[3])
local threshold = tonumber(ARGV[4])
local consecutiveFailures = tonumber(ARGV[5])
local openSeconds = tonumber(ARGV[6])
local halfOpenProbes = tonumber(ARGV[7])
local ttlSeconds = tonumber(ARGV[8])
local eventToken = ARGV[9]
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local state = redis.call('HGET', stateKey, 'state') or 'CLOSED'
if state == 'HALF_OPEN' then
    if success == 1 then
        local probesOk = redis.call('HINCRBY', stateKey, 'probes_ok', 1)
        if probesOk >= halfOpenProbes then
            redis.call('HSET', stateKey, 'state', 'CLOSED', 'open_until', '0', 'probes', '0', 'probes_ok', '0',
                    'fail_streak', '0')
            redis.call('DEL', okKey, failKey)
            redis.call('EXPIRE', stateKey, ttlSeconds)
            return 0
        end
    else
        redis.call('HSET', stateKey, 'state', 'OPEN', 'open_until', tostring(now + openSeconds * 1000),
                'probes', '0', 'probes_ok', '0', 'fail_streak', '0')
        redis.call('DEL', okKey, failKey)
        redis.call('EXPIRE', stateKey, ttlSeconds)
        return 1
    end
    redis.call('EXPIRE', stateKey, ttlSeconds)
    return 2
elseif state == 'OPEN' then
    -- Late outcomes from calls admitted before the circuit opened are ignored.
    return 1
end
local windowStart = now - windowMs
redis.call('ZREMRANGEBYSCORE', okKey, '-inf', windowStart)
redis.call('ZREMRANGEBYSCORE', failKey, '-inf', windowStart)
if success == 1 then
    redis.call('ZADD', okKey, now, eventToken)
    redis.call('HSET', stateKey, 'fail_streak', '0')
else
    redis.call('ZADD', failKey, now, eventToken)
    redis.call('HINCRBY', stateKey, 'fail_streak', 1)
end
local total = redis.call('ZCARD', okKey) + redis.call('ZCARD', failKey)
local fails = redis.call('ZCARD', failKey)
local streak = tonumber(redis.call('HGET', stateKey, 'fail_streak') or '0')
local opened = false
if streak >= consecutiveFailures then
    opened = true
end
if total >= minRequests and fails / total > threshold then
    opened = true
end
if opened then
    redis.call('HSET', stateKey, 'state', 'OPEN', 'open_until', tostring(now + openSeconds * 1000),
            'probes', '0', 'probes_ok', '0')
    redis.call('EXPIRE', stateKey, ttlSeconds)
    return 1
end
redis.call('HSET', stateKey, 'state', 'CLOSED')
redis.call('EXPIRE', stateKey, ttlSeconds)
redis.call('EXPIRE', okKey, ttlSeconds)
redis.call('EXPIRE', failKey, ttlSeconds)
return 0
