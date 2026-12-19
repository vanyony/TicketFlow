-- Keys: stock, quota, qualification, reservation, pending
local oid,target=ARGV[1],ARGV[2]
local data=redis.call('HMGET',KEYS[4],'state','uid','tid','people')
if not data[1] or data[1]=='RELEASED' or data[1]=='PAID' then return 0 end
if target=='RELEASED' then
    local people=cjson.decode(data[4])
    if redis.call('HEXISTS',KEYS[1],data[3])==0 or tonumber(redis.call('HGET',KEYS[2],data[2]) or '0')<#people then return -1 end
    for _,id in ipairs(people) do
        if redis.call('HGET',KEYS[3],id)~=oid then return -1 end
    end
    redis.call('HINCRBY',KEYS[1],data[3],#people)
    if redis.call('HINCRBY',KEYS[2],data[2],-#people)==0 then redis.call('HDEL',KEYS[2],data[2]) end
    for _,id in ipairs(people) do redis.call('HDEL',KEYS[3],id) end
end
redis.call('HSET',KEYS[4],'state',target)
redis.call('ZREM',KEYS[5],oid)
if target~='CREATED' then redis.call('EXPIRE',KEYS[4],86400) end
return 1
