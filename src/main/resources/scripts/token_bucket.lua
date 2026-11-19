-- Token bucket rate limiter, executed atomically inside Redis.
--
-- KEYS[1]  bucket key, e.g. "rate:create:203.0.113.7" (a Redis Hash: tokens, ts)
-- ARGV[1]  capacity          (max tokens = max burst)
-- ARGV[2]  refill rate       (tokens per second, may be fractional)
-- ARGV[3]  tokens requested  (normally 1)
--
-- Returns { allowed (1/0), tokens remaining (floored), retry-after in ms (0 when allowed) }
--
-- Why Lua: read-refill-consume-write must be atomic. With separate GET/SET calls, two app
-- instances could read the same token count and both let a request through.
-- Why Redis TIME: all app instances share one clock, so instance clock skew can't mint tokens.

local capacity  = tonumber(ARGV[1])
local rate      = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])

local time = redis.call('TIME')
local now_ms = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(bucket[1])
local last_ms = tonumber(bucket[2])

if tokens == nil or last_ms == nil then
  tokens = capacity          -- a new client starts with a full bucket
  last_ms = now_ms
end

-- Refill based on elapsed time, never above capacity.
local elapsed_ms = math.max(0, now_ms - last_ms)
tokens = math.min(capacity, tokens + (elapsed_ms * rate / 1000))

local allowed = 0
local retry_after_ms = 0
if tokens >= requested then
  tokens = tokens - requested
  allowed = 1
else
  retry_after_ms = math.ceil((requested - tokens) * 1000 / rate)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(now_ms))
-- An idle bucket is full again after capacity/rate seconds, so it can be dropped: it would be
-- recreated full anyway. This keeps memory bounded to active clients.
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity * 1000 / rate))

return { allowed, math.floor(tokens), retry_after_ms }
