package com.ticketflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

@Service
class ShowCache {
    record Entry(String body,long refreshAt) {}
    private final Cache<String,Entry> local=Caffeine.newBuilder().maximumSize(1000)
        .expireAfterWrite(Duration.ofSeconds(30)).build();
    private final Set<String> refreshing=ConcurrentHashMap.newKeySet();
    private final CatalogMapper mapper;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String mode;

    ShowCache(CatalogMapper mapper,StringRedisTemplate redis,ObjectMapper json,
              @Value("${ticket.cache:both}") String mode) {
        this.mapper=mapper;
        this.redis=redis;
        this.json=json;
        this.mode=mode;
    }

    private String encode(Object data) {
        try { return json.writeValueAsString(data); }
        catch(JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    private Entry write(String key,Supplier<Object> source) {
        Object value=source.get();
        Entry entry=new Entry(encode(value),System.currentTimeMillis()+(value==null?60000:1800000));
        redis.opsForValue().set(key,encode(entry),Duration.ofSeconds(value==null?60:7200+ThreadLocalRandom.current().nextInt(300)));
        return entry;
    }

    private Entry load(String key,Supplier<Object> source) {
        String raw=redis.opsForValue().get(key);
        if(raw==null) return write(key,source);
        try { return json.readValue(raw,Entry.class); }
        catch(JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    String read(String key,Supplier<Object> source) {
        if(mode.equals("off")) return encode(source.get());
        Entry hit=mode.equals("redis")?load(key,source):local.get(key,k->load(k,source));
        if(hit.refreshAt()<=System.currentTimeMillis() && refreshing.add(key)) {
            CompletableFuture.runAsync(()->{
                try {
                    if(Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key+":refresh","1",Duration.ofSeconds(10)))) {
                        Entry entry=write(key,source);
                        if(mode.equals("both")) local.put(key,entry);
                    }
                } finally { refreshing.remove(key); }
            });
        }
        return hit.body();
    }

    String catalog() {
        return read("tf:catalog",()->Map.of("shows",mapper.selectList(null),"sessions",mapper.sessions(),"tiers",mapper.tiers()));
    }

    String detail(long id) { return read("tf:show:"+id,()->mapper.selectById(id)); }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelay=300000)
    void warm() {
        if(mode.equals("off")) return;
        catalog();
        for(var show:mapper.selectList(null)) detail(show.id());
    }
}
