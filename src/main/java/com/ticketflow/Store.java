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
    private final Ledger ledger;
    private final JdbcClient db;

    private final ShowCache cache;
    private final Reservations reservations;
    Store(Ledger ledger, JdbcClient db, ShowCache cache,Reservations reservations) {
        this.cache=cache;
        this.reservations=reservations;
        this.ledger=ledger;
        this.db=db;
    }

    @GetMapping(value="/catalog",produces="application/json")
    String catalog() { return cache.catalog(); }

    @GetMapping(value="/shows/{id}",produces="application/json")
    String detail(@PathVariable long id) {
        String body=cache.detail(id);
        Problem.require(!body.equals("null"),"演出不存在");
        return body;
    }

    @GetMapping("/stocks/{sid}")
    Object stocks(@PathVariable long sid) { return reservations.stocks(sid); }

    @PostMapping("/orders")
    Object buy(@RequestBody Request input,HttpSession session,jakarta.servlet.http.HttpServletRequest http) {
        var booking=ledger.prepare(uid(session),input);
        return reservations.buy(booking,http.getRemoteAddr());
    }

    @GetMapping("/result/{sid}/{oid}")
    Object result(@PathVariable long sid,@PathVariable UUID oid,HttpSession session) {
        return reservations.result(sid,oid.toString(),uid(session));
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
        reservations.flush(oid);
    }

    @Scheduled(fixedDelay=5000)
    void closeExpired() {
        db.sql("SELECT oid,uid FROM orders WHERE state='WAIT_PAY' AND expires<=NOW(3) LIMIT 200")
            .query().listOfRows().forEach(row->ledger.finish((String)row.get("oid"),(long)row.get("uid"),"CLOSED"));
    }
}
