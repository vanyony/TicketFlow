package com.ticketflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PostConstruct;
import java.util.*;
import static com.ticketflow.Problem.require;

@Service
class Reservations {
    private final StringRedisTemplate redis;
    private final JdbcClient db;
    private final ObjectMapper json;
    private final Ledger ledger;
    private final OrderQueue queue;
    private final List<Long> sessions=new ArrayList<>();
    private static final org.slf4j.Logger log=LoggerFactory.getLogger(Reservations.class);
    private final DefaultRedisScript<String> reserve=script("reserve",String.class);
    private final DefaultRedisScript<Long> settle=script("settle",Long.class);
    private final DefaultRedisScript<Long> init=script("init",Long.class);

    Reservations(StringRedisTemplate redis,JdbcClient db,ObjectMapper json,Ledger ledger,OrderQueue queue) {
        this.redis=redis; this.db=db; this.json=json; this.ledger=ledger; this.queue=queue;
    }

    private static <T> DefaultRedisScript<T> script(String name,Class<T> type) {
        var script=new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource(name+".lua"));
        script.setResultType(type);
        return script;
    }

    private String encode(Object o) {
        try { return json.writeValueAsString(o); }
        catch(JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    private String prefix(long sid) { return "tf:{"+sid+"}:"; }

    private String pairs(String sql,long sid) {
        Map<String,String> fields=new HashMap<>();
        db.sql(sql).param(sid).query((rs,i)->fields.put(rs.getString(1),rs.getString(2))).list();
        return encode(fields);
    }

    @PostConstruct
    void warm() {
        sessions.addAll(db.sql("SELECT id FROM show_session").query(Long.class).list());
        for(long sid:sessions) {
            String p=prefix(sid);
            if(redis.hasKey(p+"config")) {
                restoreOpenOrders(sid);
                continue;
            }
            var config=db.sql("""
                SELECT UNIX_TIMESTAMP(opens)*1000 AS opens,UNIX_TIMESTAMP(ends)*1000 AS ends,quota
                FROM show_session WHERE id=?
                """).param(sid).query().singleRow();
            Long result=redis.execute(init,List.of(p+"config",p+"stock",p+"quota",p+"qualification"),
                encode(config),pairs("SELECT id,available FROM tier WHERE sid=?",sid),
                pairs("SELECT uid,used FROM quota WHERE sid=? AND used>0",sid),
                pairs("SELECT person,oid FROM qualification WHERE sid=?",sid));
            require(result!=null && result>=0,"库存数据不完整，需人工核对");
            restoreOpenOrders(sid);
        }
    }

    // Orders created before Redis was enabled already count towards the loaded inventory.
    private void restoreOpenOrders(long sid) {
        var rows=db.sql("""
            SELECT o.oid,o.uid,o.tid,JSON_ARRAYAGG(i.person) AS people
            FROM orders o JOIN item i ON o.oid=i.oid
            WHERE o.sid=? AND o.state='WAIT_PAY' GROUP BY o.oid,o.uid,o.tid
            """).param(sid).query().listOfRows();
        for(var row:rows) {
            String key=prefix(sid)+"reservation:"+row.get("oid");
            redis.execute(new DefaultRedisScript<>("""
                if redis.call('EXISTS',KEYS[1])==1 then return 0 end
                redis.call('HSET',KEYS[1],'uid',ARGV[1],'tid',ARGV[2],'people',ARGV[3],'state','CREATED')
                return 1
                """,Long.class),List.of(key),row.get("uid").toString(),row.get("tid").toString(),row.get("people").toString());
        }
    }

    Object stocks(long sid) {
        return redis.opsForHash().entries(prefix(sid)+"stock").entrySet().stream()
            .map(e->Map.of("id",Long.parseLong(e.getKey().toString()),"available",Integer.parseInt(e.getValue().toString()))).toList();
    }

    @RateLimit
    public Object buy(Booking b,String ip) {
        require(db.sql("SELECT count(*) FROM contact WHERE uid=:uid AND person IN (:ids)")
            .param("uid",b.uid()).param("ids",b.people()).query(Integer.class).single()==b.people().size(),"观演人未绑定");
        String p=prefix(b.sid());
        String oid=redis.execute(reserve,List.of(p+"stock",p+"quota",p+"qualification",p+"reservation:"+b.oid(),
            p+"request:"+b.uid()+":"+b.rid(),p+"pending",p+"config"),
            ""+b.uid(),""+b.tid(),b.oid(),encode(b.people()),encode(b));
        if(oid==null || oid.length()!=36) throw new Problem(switch(String.valueOf(oid)) {
            case "SOLD" -> "余票不足";
            case "TAKEN" -> "观演人已在本场购票或锁票";
            case "LIMIT" -> "超过账号限购";
            case "CONFLICT" -> "请求编号已用于其他订单";
            default -> "暂不可购买";
        });
        if(oid.equals(b.oid())) {
            try { queue.send(oid,encode(b),false); }
            catch(Exception e) { log.warn("Dispatch uncertain for {}, pending reconciliation",oid,e); }
        }
        return Map.of("oid",oid,"sid",b.sid());
    }

    Object result(long sid,String oid,long uid) {
        var data=redis.opsForHash().entries(prefix(sid)+"reservation:"+oid);
        require((""+uid).equals(data.get("uid")),"未找到锁票记录");
        return Map.of("state",data.get("state"));
    }

    void apply(long sid,String oid,String state) {
        String p=prefix(sid);
        Long done=redis.execute(settle,List.of(p+"stock",p+"quota",p+"qualification",p+"reservation:"+oid,
            p+"pending"),oid,state);
        require(done!=null && done>=0,"锁票数据与订单不匹配");
    }

    void flush(String oid) {
        for(var event:db.sql("SELECT * FROM outbox WHERE oid=?").param(oid).query().listOfRows()) {
            String action=(String)event.get("action");
            long sid=(long)event.get("sid");
            try {
                if(action.equals("DELAY")) {
                    apply(sid,oid,"CREATED");
                    queue.send(oid,oid,true);
                } else apply(sid,oid,action);
                db.sql("DELETE FROM outbox WHERE oid=? AND action=?").params(oid,action).update();
            } catch(Exception e) { log.warn("Will retry {} for {}",action,oid,e); }
        }
    }

    @Scheduled(fixedDelay=2000)
    void reconcile() {
        for(long sid:sessions) {
            String p=prefix(sid);
            for(String oid:redis.opsForZSet().rangeByScore(p+"pending",0,System.currentTimeMillis(),0,100)) {
                ledger.abort(sid,oid);
                String state=db.sql("SELECT state FROM reservation_guard WHERE oid=?").param(oid).query(String.class).single();
                apply(sid,oid,state.equals("CREATED")?"CREATED":"RELEASED");
            }
        }
        db.sql("SELECT DISTINCT oid FROM outbox LIMIT 100").query(String.class).list().forEach(this::flush);
    }
}
