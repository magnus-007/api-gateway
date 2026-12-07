-- Token bucket rate limiter. Runs atomically inside Redis.
--
-- Picture a bucket that holds up to `capacity` tokens and is refilled at a steady rate.
-- Each request takes one token. Empty bucket = request denied until a token drips back in.
-- This allows short bursts (up to capacity) while enforcing an average rate over time.
--
-- Instead of a timer adding tokens, we store the token count and when we last updated it,
-- and on each request add the tokens that "would have" dripped in since then.
--
-- KEYS[1]  bucket key, e.g. rl:login:ip:203.0.113.7  (a hash with fields tokens, ts)
-- ARGV[1]  capacity             (max tokens)
-- ARGV[2]  refill rate          (tokens per millisecond, may be fractional)
-- ARGV[3]  tokens requested     (normally 1)
-- Returns  { allowed (1 or 0), tokens remaining (floored), milliseconds until enough tokens }

local capacity  = tonumber(ARGV[1])
local rate      = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])

-- Use Redis' clock, not the gateway's: all gateway instances then agree on the time.
local t   = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(bucket[1])
local ts     = tonumber(bucket[2])
if tokens == nil then
  tokens = capacity         -- first request: start with a full bucket
  ts = now
end

-- Refill for the time that passed, but never above capacity.
local elapsed = math.max(0, now - ts)
tokens = math.min(capacity, tokens + elapsed * rate)

local allowed = 0
local retry_after = 0
if tokens >= requested then
  tokens = tokens - requested
  allowed = 1
else
  retry_after = math.ceil((requested - tokens) / rate)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(now))
-- Delete the key once it would be full again anyway, so idle buckets don't pile up in Redis.
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity / rate) + 1000)

return { allowed, math.floor(tokens), retry_after }
