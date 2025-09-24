package com.chendev.niostore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
abstract class RedisDiffTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.0")
            .withExposedPorts(6379);

    Server server;
    Jedis mine;
    Jedis real;

    abstract Server createServer(int port, CommandDispatcher dispatcher);

    @BeforeEach
    void setup() throws IOException {
        Store store = new Store();
        CommandDispatcher dispatcher = new CommandDispatcher(store);
        server = createServer(6379, dispatcher);
        server.start();

        mine = new Jedis("localhost", 6379);
        real = new Jedis("localhost", redis.getMappedPort(6379));
        real.flushAll();
    }

    @AfterEach
    void teardown() throws IOException {
        if (mine != null) mine.close();
        if (real != null) real.close();
        if (server != null) server.stop();
    }

    @Test
    void ping() {
        assertThat(mine.ping()).isEqualTo(real.ping());
    }

    @Test
    void setAndGet() {
        assertThat(mine.set("k1", "hello")).isEqualTo(real.set("k1", "hello"));
        assertThat(mine.get("k1")).isEqualTo(real.get("k1"));
    }

    @Test
    void getMissingKey() {
        assertThat(mine.get("nosuchkey")).isEqualTo(real.get("nosuchkey"));
    }

    @Test
    void deleteKey() {
        mine.set("k2", "bye");
        real.set("k2", "bye");
        assertThat(mine.del("k2")).isEqualTo(real.del("k2"));
        assertThat(mine.get("k2")).isEqualTo(real.get("k2"));
    }

    @Test
    void deleteHashKey() {
        mine.hset("dh", "field", "value");
        real.hset("dh", "field", "value");
        assertThat(mine.del("dh")).isEqualTo(real.del("dh"));
        assertThat(mine.hgetAll("dh")).isEqualTo(real.hgetAll("dh"));
    }

    @Test
    void incrNewKey() {
        assertThat(mine.incr("k3")).isEqualTo(real.incr("k3"));
        assertThat(mine.incr("k3")).isEqualTo(real.incr("k3"));
    }

    @Test
    void incrNonNumeric() {
        mine.set("notanum", "hello");
        real.set("notanum", "hello");
        String mineErr = "";
        String realErr = "";
        try { mine.incr("notanum"); } catch (Exception e) { mineErr = e.getMessage(); }
        try { real.incr("notanum"); } catch (Exception e) { realErr = e.getMessage(); }
        assertThat(mineErr).isEqualTo(realErr);
    }

    @Test
    void setWithExpiry() throws InterruptedException {
        mine.set("k4", "temp", new SetParams().ex(1));
        real.set("k4", "temp", new SetParams().ex(1));
        assertThat(mine.get("k4")).isEqualTo(real.get("k4"));
        Thread.sleep(2000);
        assertThat(mine.get("k4")).isEqualTo(real.get("k4"));
    }

    @Test
    void hashOperations() {
        mine.hset("k5", "f1", "v1");
        real.hset("k5", "f1", "v1");
        assertThat(mine.hget("k5", "f1")).isEqualTo(real.hget("k5", "f1"));
        assertThat(mine.hgetAll("k5")).isEqualTo(real.hgetAll("k5"));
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
        String[] mineR = sendAndPing(6379, "SET", "onlykey");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "SET", "onlykey");
        assertThat(mineR[0]).isEqualTo(redR[0]);
        assertThat(mineR[1]).isEqualTo(redR[1]);
    }

    @Test
    void msetOddArgs() throws Exception {
        String[] mineR = sendAndPing(6379, "MSET", "a", "1", "b");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "MSET", "a", "1", "b");
        assertThat(mineR[0]).isEqualTo(redR[0]);
        assertThat(mineR[1]).isEqualTo(redR[1]);
    }

    @Test
    void expireNonInteger() throws Exception {
        String[] mineR = sendAndPing(6379, "EXPIRE", "ek", "abc");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "EXPIRE", "ek", "abc");
        assertThat(mineR[0]).isEqualTo(redR[0]);
        assertThat(mineR[1]).isEqualTo(redR[1]);
    }

    @Test
    void setExNonInteger() throws Exception {
        String[] mineR = sendAndPing(6379, "SET", "xk", "val", "EX", "abc");
        String[] redR = sendAndPing(redis.getMappedPort(6379), "SET", "xk", "val", "EX", "abc");
        assertThat(mineR[0]).isEqualTo(redR[0]);
        assertThat(mineR[1]).isEqualTo(redR[1]);
    }

    @Test
    void setExBadValueKeepsOriginal() throws Exception {
        mine.set("ak", "original", new SetParams().ex(100));
        String[] resps = sendAndPing(6379, "SET", "ak", "replaced", "EX", "abc");
        assertThat(resps[0]).startsWith("-ERR");
        assertThat(resps[1]).isEqualTo("+PONG");
        assertThat(mine.get("ak")).isEqualTo("original");
    }

    @Test
    void malformedFrameClosesConnection() throws Exception {
        String[] mineR = sendRawAndPing(6379, "*1\r\n$-1\r\n".getBytes());
        String[] redR = sendRawAndPing(redis.getMappedPort(6379), "*1\r\n$-1\r\n".getBytes());
        assertThat(mineR[0]).isEqualTo(redR[0]);
        assertThat(mineR[1]).isNull();
        assertThat(redR[1]).isNull();
    }

    @Test
    void wrongTypeStringToHash() {
        mine.set("wt1", "hello");
        real.set("wt1", "hello");
        String mineErr = "";
        String realErr = "";
        try { mine.hset("wt1", "f", "v"); } catch (Exception e) { mineErr = e.getMessage(); }
        try { real.hset("wt1", "f", "v"); } catch (Exception e) { realErr = e.getMessage(); }
        assertThat(mineErr).isEqualTo(realErr);
    }

    @Test
    void wrongTypeHashToString() {
        mine.hset("wt2", "f", "v");
        real.hset("wt2", "f", "v");
        String mineErr = "";
        String realErr = "";
        try { mine.get("wt2"); } catch (Exception e) { mineErr = e.getMessage(); }
        try { real.get("wt2"); } catch (Exception e) { realErr = e.getMessage(); }
        assertThat(mineErr).isEqualTo(realErr);
    }

    @Test
    void setOverwritesHash() {
        mine.hset("wt3", "f", "v");
        real.hset("wt3", "f", "v");
        assertThat(mine.set("wt3", "now a string")).isEqualTo(real.set("wt3", "now a string"));
        assertThat(mine.get("wt3")).isEqualTo(real.get("wt3"));
    }

    @Test
    void delWorksOnAnyType() {
        mine.hset("wt4", "f", "v");
        real.hset("wt4", "f", "v");
        assertThat(mine.del("wt4")).isEqualTo(real.del("wt4"));
        assertThat(mine.hgetAll("wt4")).isEqualTo(real.hgetAll("wt4"));
    }

    @Test
    void hdelLastFieldRemovesKey() {
        mine.hset("wt5", "f", "v");
        real.hset("wt5", "f", "v");
        mine.hdel("wt5", "f");
        real.hdel("wt5", "f");
        assertThat(mine.get("wt5")).isEqualTo(real.get("wt5"));
    }
}