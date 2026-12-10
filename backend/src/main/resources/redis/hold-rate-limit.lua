local count = redis.call('INCR', KEYS[1])

if count == 1 then
    redis.call('EXPIRE', KEYS[1], ARGV[2])
end

if count > tonumber(ARGV[1]) then
    local remainingMillis = redis.call('PTTL', KEYS[1])
    return math.max(1, math.ceil(remainingMillis / 1000))
end

return 0
