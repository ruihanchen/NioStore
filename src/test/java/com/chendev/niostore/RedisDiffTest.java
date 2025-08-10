package com.chendev.niostore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.params.SetParams;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class RedisDiffTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.0")
            .withExposedPorts(6379);

    static Server nioServer;
    static Jedis nio;
    static Jedis real;

    @BeforeAll
    static void setup() throws IOException {
        Store store = new Store();
        CommandDispatcher dispatcher = new CommandDispatcher(store);
        nioServer = new NioServer(6379, dispatcher);
        nioServer.start();

        nio = new Jedis("localhost", 6379);
        real = new Jedis("localhost", redis.getMappedPort(6379));
    }

    @AfterAll
    static void teardown() throws IOException {
        if (nio != null) nio.close();
        if (real != null) real.close();
        if (nioServer != null) nioServer.stop();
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
    void deleteHashKey() {
        nio.hset("dh", "field", "value");
        real.hset("dh", "field", "value");
        assertThat(nio.del("dh")).isEqualTo(real.del("dh"));
        assertThat(nio.hgetAll("dh")).isEqualTo(real.hgetAll("dh"));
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

    private String[] sendRawAndPing(int port, byte[] rawBytes) throws Exception {
        try (Socket s = new Socket("localhost", port)) {
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));

            out.write(rawBytes);
            out.flush();
            String resp = in.readLine();

            String ping;
            try {
                out.write("*1\r\n$4\r\nPING\r\n".getBytes());
                out.flush();
                ping = in.readLine();
            } catch (Exception e) {
                ping = null;
            }

            return new String[]{resp, ping};
        }
    }

    private String[] sendAndPing(int port, String... args) throws Exception {
        StringBuilder cmd = new StringBuilder("*" + args.length + "\r\n");
        for (String arg : args) {
            cmd.append("$").append(arg.length()).append("\r\n").append(arg).append("\r\n");
        }
        return sendRawAndPing(port, cmd.toString().getBytes());
    }

    @Test
    void setMissingValue() throws Exception {
        String[] nioR = sendAndPing(6379, "SET", "onlykey");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "SET", "onlykey");
        assertThat(nioR[0]).isEqualTo(redR[0]);
        assertThat(nioR[1]).isEqualTo(redR[1]);
    }

    @Test
    void msetOddArgs() throws Exception {
        String[] nioR = sendAndPing(6379, "MSET", "a", "1", "b");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "MSET", "a", "1", "b");
        assertThat(nioR[0]).isEqualTo(redR[0]);
        assertThat(nioR[1]).isEqualTo(redR[1]);
    }

    @Test
    void expireNonInteger() throws Exception {
        String[] nioR = sendAndPing(6379, "EXPIRE", "ek", "abc");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "EXPIRE", "ek", "abc");
        assertThat(nioR[0]).isEqualTo(redR[0]);
        assertThat(nioR[1]).isEqualTo(redR[1]);
    }

    @Test
    void setExNonInteger() throws Exception {
        String[] nioR = sendAndPing(6379, "SET", "xk", "val", "EX", "abc");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "SET", "xk", "val", "EX", "abc");
        assertThat(nioR[0]).isEqualTo(redR[0]);
        assertThat(nioR[1]).isEqualTo(redR[1]);
    }

    @Test
    void setExBadValueKeepsOriginal() throws Exception {
        nio.set("ak", "original", new SetParams().ex(100));
        String[] resps = sendAndPing(6379, "SET", "ak", "replaced", "EX", "abc");
        assertThat(resps[0]).startsWith("-ERR");
        assertThat(resps[1]).isEqualTo("+PONG");
        assertThat(nio.get("ak")).isEqualTo("original");
    }

    @Test
    void malformedFrameClosesConnection() throws Exception {
        String[] nioR = sendRawAndPing(6379, "*1\r\n$-1\r\n".getBytes());
        String[] redR = sendRawAndPing(redis.getMappedPort(6379), "*1\r\n$-1\r\n".getBytes());
        assertThat(nioR[0]).isEqualTo(redR[0]);
        assertThat(nioR[1]).isNull();
        assertThat(redR[1]).isNull();
    }
}