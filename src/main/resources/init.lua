if redis.call('EXISTS',KEYS[1])==1 then return 0 end
for i=2,4 do
    if redis.call('EXISTS',KEYS[i])==1 then return -1 end
end
for i=1,4 do
    for field,value in pairs(cjson.decode(ARGV[i])) do
        redis.call('HSET',KEYS[i],field,value)
    end
end
return 1
