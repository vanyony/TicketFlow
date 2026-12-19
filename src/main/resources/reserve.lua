-- Keys: stock, quota, qualification, reservation, request, pending, config
local uid,tid,oid,people = ARGV[1],ARGV[2],ARGV[3],cjson.decode(ARGV[4])
local prior=redis.call('GET',KEYS[5])
if prior then
    if string.sub(prior,37) ~= tid..':'..ARGV[4] then return 'CONFLICT' end
    return string.sub(prior,1,36)
end
local t=redis.call('TIME')
local now=t[1]*1000+math.floor(t[2]/1000)
local config=redis.call('HMGET',KEYS[7],'opens','ends','quota')
if not config[1] or now<tonumber(config[1]) or now>=tonumber(config[2]) then return 'CLOSED' end
local n=#people
if n<1 or n>4 then return 'INVALID' end
if tonumber(redis.call('HGET',KEYS[1],tid) or '-1')<n then return 'SOLD' end
if tonumber(redis.call('HGET',KEYS[2],uid) or '0')+n>tonumber(config[3]) then return 'LIMIT' end
local seen={}
for _,id in ipairs(people) do
    if seen[id] or redis.call('HEXISTS',KEYS[3],id)==1 then return 'TAKEN' end
    seen[id]=true
end
redis.call('HINCRBY',KEYS[1],tid,-n)
redis.call('HINCRBY',KEYS[2],uid,n)
for _,id in ipairs(people) do redis.call('HSET',KEYS[3],id,oid) end
redis.call('HSET',KEYS[4],'uid',uid,'tid',tid,'people',ARGV[4],'state','RESERVED','body',ARGV[5])
redis.call('SET',KEYS[5],oid..tid..':'..ARGV[4],'EX',86400)
redis.call('ZADD',KEYS[6],now+60000,oid)
return oid
