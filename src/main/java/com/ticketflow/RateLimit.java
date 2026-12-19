package com.ticketflow;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.lang.annotation.*;
import java.util.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@interface RateLimit {
    int user() default 3;
    int ip() default 30;
    int session() default 5000;
}

@Aspect
@Component
class Throttle {
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> script=new DefaultRedisScript<>();

    Throttle(StringRedisTemplate redis) {
        this.redis=redis;
        script.setLocation(new ClassPathResource("limit.lua"));
        script.setResultType(Long.class);
    }

    private void check(String key,int window,int max) {
        if(!Long.valueOf(1).equals(redis.execute(script,List.of("tf:limit:"+key),
                String.valueOf(window),String.valueOf(max),UUID.randomUUID().toString())))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"请求过于频繁");
    }

    @Around("@annotation(rule) && args(booking,ip)")
    public Object limit(ProceedingJoinPoint call,RateLimit rule,Booking booking,String ip) throws Throwable {
        check("user:"+booking.uid(),5000,rule.user());
        check("ip:"+ip,1000,rule.ip());
        check("session:"+booking.sid(),1000,rule.session());
        return call.proceed();
    }
}
