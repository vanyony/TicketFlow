package com.ticketflow;

import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.ticketflow.Accounts.uid;

@RestController
@RequestMapping("/api")
class Store {
    private final CatalogMapper catalog;
    private final Ledger ledger;
    private final JdbcClient db;

    Store(CatalogMapper catalog, Ledger ledger, JdbcClient db) {
        this.catalog=catalog;
        this.ledger=ledger;
        this.db=db;
    }

    @GetMapping("/catalog")
    Object catalog() {
        return Map.of("shows",catalog.selectList(null),"sessions",catalog.sessions(),"tiers",catalog.tiers());
    }

    @GetMapping("/stocks/{sid}")
    Object stocks(@PathVariable long sid) { return catalog.stocks(sid); }

    @PostMapping("/orders")
    Object buy(@RequestBody Request input,HttpSession session) {
        var booking=ledger.prepare(uid(session),input);
        for(int attempt=0;attempt<3;attempt++) {
            try {
                return Map.of("oid",ledger.create(booking));
            } catch(org.springframework.dao.CannotAcquireLockException conflict) {
                if(attempt==2) throw new Problem("系统繁忙，请重试");
            }
        }
        throw new IllegalStateException();
    }

    @GetMapping("/orders")
    Object orders(HttpSession session) {
        return db.sql("""
            SELECT o.*,p.title,t.name,a.name AS attendee,i.ticket FROM orders o
            JOIN item i ON i.oid=o.oid JOIN attendee a ON a.id=i.person
            JOIN tier t ON t.id=o.tid JOIN show_session s ON s.id=o.sid
            JOIN performance p ON p.id=s.performance_id
            WHERE o.uid=? ORDER BY o.created DESC,o.oid,i.person
            """).param(uid(session)).query().listOfRows();
    }

    @PostMapping("/orders/{oid}/{action:pay|cancel}")
    void finish(@PathVariable String oid,@PathVariable String action,HttpSession session) {
        ledger.finish(oid,uid(session),action.equals("pay")?"PAID":"CANCELLED");
    }

    @Scheduled(fixedDelay=5000)
    void closeExpired() {
        db.sql("SELECT oid,uid FROM orders WHERE state='WAIT_PAY' AND expires<=NOW(3) LIMIT 200")
            .query().listOfRows().forEach(row->ledger.finish((String)row.get("oid"),(long)row.get("uid"),"CLOSED"));
    }
}
