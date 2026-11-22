-- KEYS[1] = stock key (e.g. stock:product:1)
-- ARGV[1] = quantity to deduct (e.g. 1)
--
-- Returns:
--   >= 0 : remaining stock after deduction
--   -1   : not enough stock (no deduction performed)
--   -2   : key does not exist (product not seeded)

local key = KEYS[1]
local qty = tonumber(ARGV[1])

local current = redis.call('GET', key)
if not current then
    return -2
end

local stock = tonumber(current)
if stock < qty then
    return -1
end

redis.call('DECRBY', key, qty)
return stock - qty
