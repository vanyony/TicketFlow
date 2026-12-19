package com.ticketflow;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.ticketflow.Problem.require;

record Request(UUID rid, long tid, List<Long> people) {}
record Booking(String oid, long uid, String rid, long sid, long tid, List<Long> people,
               int price, int quota, long expires) {}

@Service
class Ledger {
    private final JdbcClient db;
    record Tier(long sid,int price,int quota) {}
    private final Map<Long,Tier> tiers=new HashMap<>();
    Ledger(JdbcClient db) { this.db=db; }

    @jakarta.annotation.PostConstruct
    void loadTiers() {
        db.sql("SELECT t.id,t.sid,t.price,s.quota FROM tier t JOIN show_session s ON t.sid=s.id")
            .query((rs,i)->tiers.put(rs.getLong(1),new Tier(rs.getLong(2),rs.getInt(3),rs.getInt(4)))).list();
    }

    Booking prepare(long uid, Request request) {
        var people = request.people();
        require(request.rid()!=null && people!=null && !people.isEmpty() && people.size()<=4
            && !people.contains(null) && new HashSet<>(people).size()==people.size(),"请选择 1–4 位不同的观演人");
        Tier tier=tiers.get(request.tid());
        require(tier!=null,"票档不存在");
        return new Booking(UUID.randomUUID().toString(),uid,request.rid().toString(),tier.sid(),request.tid(),
            people.stream().sorted().toList(),tier.price(),tier.quota(),System.currentTimeMillis()+900000);
    }

    @Transactional
    public String create(Booking b) {
        if(db.sql("INSERT IGNORE INTO reservation_guard VALUES(?,'CREATED')").param(b.oid()).update()==0) {
            require("CREATED".equals(db.sql("SELECT state FROM reservation_guard WHERE oid=?")
                .param(b.oid()).query(String.class).single()),"锁票已终止");
            return b.oid();
        }
        require(b.expires()>System.currentTimeMillis(),"锁票已到期");
        int n=b.people().size();
        db.sql("INSERT INTO quota(sid,uid) VALUES(?,?) ON DUPLICATE KEY UPDATE used=used")
            .params(b.sid(),b.uid()).update();
        var existing=db.sql("SELECT oid,tid FROM orders WHERE uid=? AND rid=? FOR UPDATE")
            .params(b.uid(),b.rid()).query().listOfRows().stream().findFirst();
        if(existing.isPresent()) {
            String oid=existing.get().get("oid").toString();
            require(existing.get().get("tid").equals(b.tid()) && db.sql("SELECT person FROM item WHERE oid=? ORDER BY person")
                .param(oid).query(Long.class).list().equals(b.people()),"请求编号已用于其他订单");
            require(oid.equals(b.oid()),"请求编号已处理");
            return oid;
        }
        require(db.sql("UPDATE quota SET used=used+? WHERE sid=? AND uid=? AND used+?<=?")
            .params(n,b.sid(),b.uid(),n,b.quota()).update()==1,"超过账号限购");
        for(long person:b.people()) {
            require(db.sql("INSERT IGNORE INTO qualification VALUES(?,?,?)").params(b.sid(),person,b.oid()).update()==1,
                "观演人已在本场购票或锁票");
            db.sql("INSERT INTO item(oid,person) VALUES(?,?)").params(b.oid(),person).update();
        }
        require(db.sql("UPDATE tier SET available=available-?,held=held+? WHERE id=? AND available>=?")
            .params(n,n,b.tid(),n).update()==1,"余票不足");
        db.sql("""
            INSERT INTO orders(oid,uid,rid,sid,tid,qty,amount,state,expires)
            VALUES(?,?,?,?,?,?,?,'WAIT_PAY',FROM_UNIXTIME(?/1000.0))
            """).params(b.oid(),b.uid(),b.rid(),b.sid(),b.tid(),n,n*b.price(),b.expires()).update();
        db.sql("INSERT INTO outbox VALUES(?,?,'DELAY')").params(b.oid(),b.sid()).update();
        return b.oid();
    }

    @Transactional
    public void abort(long sid,String oid) {
        if(db.sql("INSERT IGNORE INTO reservation_guard VALUES(?,'ABORTED')").param(oid).update()==1)
            db.sql("INSERT INTO outbox VALUES(?,?,'RELEASED')").params(oid,sid).update();
    }

    @Transactional
    public void finish(String oid,long uid,String state) {
        boolean pay=state.equals("PAID");
        String condition=state.equals("CLOSED") ? "expires<=NOW(3)" : "expires>NOW(3)";
        int changed=db.sql("UPDATE orders SET state=? WHERE oid=? AND uid=? AND state='WAIT_PAY' AND "+condition)
            .params(state,oid,uid).update();
        var order=db.sql("SELECT * FROM orders WHERE oid=? AND uid=?").params(oid,uid).query().listOfRows().stream().findFirst()
            .orElseThrow(()->new Problem("订单不存在"));
        if(changed==0) {
            require(state.equals(order.get("state")) || state.equals("CLOSED"),"订单已过期或状态已改变");
            return;
        }
        int n=(int)order.get("qty");
        if(pay) {
            db.sql("UPDATE item SET ticket=UUID() WHERE oid=?").param(oid).update();
        } else {
            db.sql("UPDATE quota SET used=used-? WHERE sid=? AND uid=?").params(n,order.get("sid"),uid).update();
            db.sql("DELETE FROM qualification WHERE oid=?").param(oid).update();
        }
        String column=pay?"sold":"available";
        db.sql("INSERT INTO outbox VALUES(?,?,?)").params(oid,order.get("sid"),pay?"PAID":"RELEASED").update();
        db.sql("UPDATE tier SET held=held-?,"+column+"="+column+"+? WHERE id=?")
            .params(n,n,order.get("tid")).update();
    }
}
