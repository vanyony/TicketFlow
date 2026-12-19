package com.ticketflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.*;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.Message;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;
import java.nio.charset.StandardCharsets;

@Component
class OrderQueue {
    private final DefaultMQProducer producer=new DefaultMQProducer("tf-producer");
    private final DefaultMQPushConsumer consumer=new DefaultMQPushConsumer("tf-consumer");
    private final Ledger ledger;
    private final Reservations reservations;
    private final JdbcClient db;
    private final ObjectMapper json;

    OrderQueue(Ledger ledger,@Lazy Reservations reservations,JdbcClient db,ObjectMapper json) {
        this.ledger=ledger; this.reservations=reservations; this.db=db; this.json=json;
    }

    @PostConstruct
    void start() throws Exception {
        producer.setNamesrvAddr("127.0.0.1:29876");
        producer.setVipChannelEnabled(false);
        producer.start();
        consumer.setNamesrvAddr("127.0.0.1:29876");
        consumer.setVipChannelEnabled(false);
        consumer.subscribe("tf-create","*");
        consumer.subscribe("tf-close","*");
        consumer.setConsumeThreadMin(4);
        consumer.setConsumeThreadMax(12);
        consumer.registerMessageListener((MessageListenerConcurrently)(messages,ctx)->{
            try {
                for(var msg:messages) {
                    String body=new String(msg.getBody(),StandardCharsets.UTF_8);
                    if(msg.getTopic().equals("tf-close")) {
                        var uid=db.sql("SELECT uid FROM orders WHERE oid=?").param(body).query(Long.class).optional();
                        uid.ifPresent(user->ledger.finish(body,user,"CLOSED"));
                        reservations.flush(body);
                    } else {
                        Booking b=json.readValue(body,Booking.class);
                        try { ledger.create(b); }
                        catch(Problem rejected) { ledger.abort(b.sid(),b.oid()); }
                        reservations.flush(b.oid());
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            } catch(Exception e) {
                LoggerFactory.getLogger(OrderQueue.class).warn("Retry delivery",e);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        });
        consumer.start();
    }

    void send(String oid,String body,boolean delay) throws Exception {
        Message msg=new Message(delay?"tf-close":"tf-create","*",oid,body.getBytes(StandardCharsets.UTF_8));
        if(delay) msg.setDelayTimeLevel(15);
        if(producer.send(msg).getSendStatus()!=SendStatus.SEND_OK) throw new IllegalStateException("Delivery not confirmed");
    }

    @PreDestroy
    void close() { consumer.shutdown(); producer.shutdown(); }
}
