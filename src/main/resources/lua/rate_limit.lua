-- KEYS[1] = bucket key (e.g., rate:client:test-client)
-- ARGV[1] = capacity (max tokens)
-- ARGV[2] = refill rate (tokens per second)
-- ARGV[3] = current epoch ms
--
-- Returns: { allowed (0 or 1), retry_after_ms, remaining_tokens }

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refill_rate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])

local bucket = redis.call('HMGET', key, 'tokens', 'last_refill')
local tokens = tonumber(bucket[1])
local last_refill = tonumber(bucket[2])

-- First time we see this client: start with a full bucket
if tokens == nil then
    tokens = capacity
    last_refill = now
end

-- Refill based on elapsed time
local elapsed_seconds = (now - last_refill) / 1000.0
local refill = elapsed_seconds * refill_rate
tokens = math.min(capacity, tokens + refill)

if tokens < 1 then
    -- Not enough tokens. Compute how long until the next token is available.
    local wait_ms = math.ceil((1 - tokens) / refill_rate * 1000)
    return { 0, wait_ms, math.floor(tokens) }
end

-- Consume one token
tokens = tokens - 1

redis.call('HMSET', key, 'tokens', tokens, 'last_refill', now)
-- Expire the bucket after it would take to fully refill + 60s buffer
local ttl_ms = math.ceil(capacity / refill_rate * 1000) + 60000
redis.call('PEXPIRE', key, ttl_ms)

return { 1, 0, math.floor(tokens) }
