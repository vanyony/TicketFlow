package com.ticketflow;

import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.*;
import java.util.*;
import static com.ticketflow.Problem.require;

@RestController
@RequestMapping("/api")
class Accounts {
    private final JdbcClient db;
    Accounts(JdbcClient db) { this.db = db; }

    record Login(String username, String password) {}
    record Contact(String name, String code) {}

    static long uid(HttpSession session) {
        Long id = (Long) session.getAttribute("uid");
        require(id != null, "请先登录");
        return id;
    }

    private byte[] hash(String password, byte[] salt) throws GeneralSecurityException {
        var key = new PBEKeySpec(password.toCharArray(), salt, 600000, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).getEncoded();
    }

    @PostMapping("/{action:register|login}")
    void auth(@PathVariable String action, @RequestBody Login input, HttpSession session) throws GeneralSecurityException {
        require(input.username != null && input.username.matches("[a-zA-Z0-9_]{3,32}")
                && input.password != null && input.password.length() >= 8 && input.password.length() <= 128,
                "用户名为 3–32 位字母、数字或下划线，密码为 8–128 位");
        var hex = HexFormat.of();
        if (action.equals("register")) {
            var salt = new SecureRandom().generateSeed(16);
            db.sql("INSERT INTO account(username,password_hash) VALUES(?,?)")
                .params(input.username, hex.formatHex(salt) + ":" + hex.formatHex(hash(input.password,salt))).update();
        }
        var row = db.sql("SELECT * FROM account WHERE username=?").param(input.username).query().listOfRows().stream().findFirst()
            .orElseThrow(() -> new Problem("用户名或密码错误"));
        var parts = row.get("password_hash").toString().split(":");
        require(MessageDigest.isEqual(hex.parseHex(parts[1]),hash(input.password,hex.parseHex(parts[0]))), "用户名或密码错误");
        session.setAttribute("uid",row.get("id"));
        session.setAttribute("username",row.get("username"));
    }

    @PostMapping("/logout")
    void logout(HttpSession session) { session.invalidate(); }

    @GetMapping("/me")
    Object me(HttpSession session) {
        if (session.getAttribute("uid") == null) return Map.of();
        return Map.of("username",session.getAttribute("username"),"people",
            db.sql("SELECT a.* FROM attendee a JOIN contact c ON a.id=c.person WHERE uid=?")
              .param(uid(session)).query().listOfRows());
    }

    @Transactional
    @PostMapping("/people")
    void add(@RequestBody Contact input, HttpSession session) {
        long user = uid(session);
        require(input.name != null && !input.name.isBlank() && input.name.length() <= 32
            && input.code != null && input.code.matches("TF[0-9]{4,12}"),"请填写姓名和 TF 开头的 4–12 位模拟编号");
        db.sql("INSERT INTO attendee(name,code) VALUES(?,?) ON DUPLICATE KEY UPDATE id=id")
            .params(input.name,input.code).update();
        require(db.sql("INSERT IGNORE INTO contact SELECT ?,id FROM attendee WHERE code=? AND name=?")
            .params(user,input.code,input.name).update()==1,"已添加或编号与姓名不匹配");
    }

    @DeleteMapping("/people/{id}")
    void remove(@PathVariable long id, HttpSession session) {
        db.sql("DELETE FROM contact WHERE uid=? AND person=?").params(uid(session),id).update();
    }
}
