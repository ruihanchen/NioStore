package com.chendev.niostore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.params.SetParams;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class RedisDiffTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.0")
            .withExposedPorts(6379);

    static Jedis nio;
    static Jedis real;

    @BeforeAll
    static void setup() throws Exception {
        new Thread(() -> {
            try {
                NioServer.main(new String[]{});
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }).start();
        Thread.sleep(1000);

        nio = new Jedis("localhost", 6379);
        real = new Jedis("localhost", redis.getMappedPort(6379));
    }

    @AfterAll
    static void teardown() {
        if (nio != null) nio.close();
        if (real != null) real.close();
    }

    @Test
    void ping() {
        assertThat(nio.ping()).isEqualTo(real.ping());
    }

    @Test
    void setAndGet() {
        assertThat(nio.set("k1", "hello")).isEqualTo(real.set("k1", "hello"));
        assertThat(nio.get("k1")).isEqualTo(real.get("k1"));
    }

    @Test
    void getMissingKey() {
        assertThat(nio.get("nosuchkey")).isEqualTo(real.get("nosuchkey"));
    }

    @Test
    void deleteKey() {
        nio.set("k2", "bye");
        real.set("k2", "bye");
        assertThat(nio.del("k2")).isEqualTo(real.del("k2"));
        assertThat(nio.get("k2")).isEqualTo(real.get("k2"));
    }

    @Test
    void incrNewKey() {
        assertThat(nio.incr("k3")).isEqualTo(real.incr("k3"));
        assertThat(nio.incr("k3")).isEqualTo(real.incr("k3"));
    }

    @Test
    void incrNonNumeric() {
        nio.set("notanum", "hello");
        real.set("notanum", "hello");
        String nioErr = "";
        String realErr = "";
        try { nio.incr("notanum"); } catch (Exception e) { nioErr = e.getMessage(); }
        try { real.incr("notanum"); } catch (Exception e) { realErr = e.getMessage(); }
        assertThat(nioErr).isEqualTo(realErr);
    }

    @Test
    void setWithExpiry() throws InterruptedException {
        nio.set("k4", "temp", new SetParams().ex(1));
        real.set("k4", "temp", new SetParams().ex(1));
        assertThat(nio.get("k4")).isEqualTo(real.get("k4"));
        Thread.sleep(2000);
        assertThat(nio.get("k4")).isEqualTo(real.get("k4"));
    }

    @Test
    void hashOperations() {
        nio.hset("k5", "f1", "v1");
        real.hset("k5", "f1", "v1");
        assertThat(nio.hget("k5", "f1")).isEqualTo(real.hget("k5", "f1"));
        assertThat(nio.hgetAll("k5")).isEqualTo(real.hgetAll("k5"));
    }
}