package com.chendev.niostore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CommandDispatcher {

    private static final Logger logger = LoggerFactory.getLogger(CommandDispatcher.class);
    private static final byte[] WRONGTYPE =
            "-WRONGTYPE Operation against a key holding the wrong kind of value\r\n".getBytes();

    @FunctionalInterface
    interface CommandHandler {
        void handle(SocketChannel channel, List<byte[]> parts) throws IOException;
    }

    private final Map<String, byte[]> store;
    private final Map<String, Map<String, byte[]>> hashes;
    private final Map<String, Long> expires;
    private final Map<String, CommandHandler> handlers = new HashMap<>();
    private final Map<String, Integer> minArgs = new HashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final long latencyMs;

    public CommandDispatcher(Store dataStore) {
        this(dataStore, 0);
    }

    public CommandDispatcher(Store dataStore, long latencyMs) {
        this.store = dataStore.strings();
        this.hashes = dataStore.hashes();
        this.expires = dataStore.expires();
        this.latencyMs = latencyMs;

        register("PING", 1, this::ping);
        register("ECHO", 2, this::echo);
        register("SET", 3, this::set);
        register("GET", 2, this::get);
        register("DEL", 2, this::del);
        register("INCR", 2, this::incr);
        register("MGET", 2, this::mget);
        register("MSET", 3, this::mset);
        register("HSET", 4, this::hset);
        register("HGET", 3, this::hget);
        register("HDEL", 3, this::hdel);
        register("HEXISTS", 3, this::hexists);
        register("HGETALL", 2, this::hgetall);
        register("HLEN", 2, this::hlen);
        register("EXPIRE", 3, this::expire);
        register("TTL", 2, this::ttl);
    }

    private void register(String name, int min, CommandHandler handler) {
        handlers.put(name, handler);
        minArgs.put(name, min);
    }

    public void dispatch(SocketChannel channel, List<byte[]> parts) throws IOException {
        String command = new String(parts.get(0)).toUpperCase();
        logger.debug(command);

        CommandHandler handler = handlers.get(command);
        if (handler == null) {
            channel.write(ByteBuffer.wrap(("-ERR unknown command '" + command + "'\r\n").getBytes()));
            return;
        }

        int min = minArgs.getOrDefault(command, 1);
        if (parts.size() < min) {
            channel.write(ByteBuffer.wrap(
                    ("-ERR wrong number of arguments for '" + command.toLowerCase() + "' command\r\n").getBytes()));
            return;
        }

        // simulate slow downstream for benchmark experiments
        if (latencyMs > 0) {
            try { Thread.sleep(latencyMs); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // only handler.handle() touches the store
        lock.lock();
        try {
            handler.handle(channel, parts);
        } finally {
            lock.unlock();
        }
    }

    public void removeExpiredKeys() {
        lock.lock();
        try {
            if (expires.isEmpty()) return;

            long now = System.currentTimeMillis();
            List<String> keys = new ArrayList<>(expires.keySet());
            Collections.shuffle(keys);
            int sampleSize = Math.min(20, keys.size());
            List<String> expired = new ArrayList<>();

            for (int i = 0; i < sampleSize; i++) {
                String key = keys.get(i);
                Long deadline = expires.get(key);
                if (deadline != null && now > deadline) {
                    expired.add(key);
                }
            }

            for (String key : expired) {
                store.remove(key);
                hashes.remove(key);
                expires.remove(key);
            }
        } finally {
            lock.unlock();
        }
    }

    private boolean isExpired(String key) {
        Long deadline = expires.get(key);
        if (deadline != null && System.currentTimeMillis() > deadline) {
            store.remove(key);
            hashes.remove(key);
            expires.remove(key);
            return true;
        }
        return false;
    }

    private void ping(SocketChannel channel, List<byte[]> parts) throws IOException {
        channel.write(ByteBuffer.wrap("+PONG\r\n".getBytes()));
    }

    private void echo(SocketChannel channel, List<byte[]> parts) throws IOException {
        writeBulkString(channel, parts.get(1));
    }

    private void set(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));

        Long expireAt = null;
        if (parts.size() > 3) {
            String option = new String(parts.get(3)).toUpperCase();
            if (option.equals("EX") || option.equals("PX")) {
                if (parts.size() < 5) {
                    channel.write(ByteBuffer.wrap("-ERR syntax error\r\n".getBytes()));
                    return;
                }
                int amount;
                try {
                    amount = Integer.parseInt(new String(parts.get(4)));
                } catch (NumberFormatException e) {
                    channel.write(ByteBuffer.wrap("-ERR value is not an integer or out of range\r\n".getBytes()));
                    return;
                }
                expireAt = System.currentTimeMillis() + (option.equals("EX") ? amount * 1000L : amount);
            }
        }

        store.put(k, parts.get(2));
        hashes.remove(k); // SET overwrites any type
        if (expireAt != null) {
            expires.put(k, expireAt);
        } else {
            expires.remove(k);
        }

        channel.write(ByteBuffer.wrap("+OK\r\n".getBytes()));
    }

    private void get(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (hashes.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        byte[] value = store.get(k);
        if (value == null) {
            channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
        } else {
            writeBulkString(channel, value);
        }
    }

    private void del(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        boolean removed = store.remove(k) != null;
        removed |= hashes.remove(k) != null;
        expires.remove(k);
        channel.write(ByteBuffer.wrap((":" + (removed ? 1 : 0) + "\r\n").getBytes()));
    }

    private void incr(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (hashes.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        byte[] raw = store.get(k);
        long value;
        try {
            value = raw == null ? 0 : Long.parseLong(new String(raw));
        } catch (NumberFormatException e) {
            channel.write(ByteBuffer.wrap("-ERR value is not an integer or out of range\r\n".getBytes()));
            return;
        }
        value++;
        store.put(k, String.valueOf(value).getBytes());
        channel.write(ByteBuffer.wrap((":" + value + "\r\n").getBytes()));
    }

    private void mget(SocketChannel channel, List<byte[]> parts) throws IOException {
        int numKeys = parts.size() - 1;
        channel.write(ByteBuffer.wrap(("*" + numKeys + "\r\n").getBytes()));
        for (int i = 1; i < parts.size(); i++) {
            String k = new String(parts.get(i));
            isExpired(k);
            byte[] value = store.get(k);
            if (value == null) {
                channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
            } else {
                writeBulkString(channel, value);
            }
        }
    }

    private void mset(SocketChannel channel, List<byte[]> parts) throws IOException {
        if ((parts.size() - 1) % 2 != 0) {
            channel.write(ByteBuffer.wrap("-ERR wrong number of arguments for 'mset' command\r\n".getBytes()));
            return;
        }
        for (int i = 1; i < parts.size(); i += 2) {
            String k = new String(parts.get(i));
            hashes.remove(k);
            store.put(k, parts.get(i + 1));
        }
        channel.write(ByteBuffer.wrap("+OK\r\n".getBytes()));
    }

    private void hset(SocketChannel channel, List<byte[]> parts) throws IOException {
        if ((parts.size() - 2) % 2 != 0) {
            channel.write(ByteBuffer.wrap("-ERR wrong number of arguments for 'hset' command\r\n".getBytes()));
            return;
        }
        String k = new String(parts.get(1));
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        Map<String, byte[]> hash = hashes.computeIfAbsent(k, x -> new HashMap<>());
        int added = 0;
        for (int i = 2; i < parts.size(); i += 2) {
            String field = new String(parts.get(i));
            if (!hash.containsKey(field)) added++;
            hash.put(field, parts.get(i + 1));
        }
        channel.write(ByteBuffer.wrap((":" + added + "\r\n").getBytes()));
    }

    private void hget(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        String field = new String(parts.get(2));
        Map<String, byte[]> hash = hashes.get(k);
        byte[] value = hash != null ? hash.get(field) : null;
        if (value == null) {
            channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
        } else {
            writeBulkString(channel, value);
        }
    }

    private void hdel(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        Map<String, byte[]> hash = hashes.get(k);
        int removed = 0;
        if (hash != null) {
            for (int i = 2; i < parts.size(); i++) {
                if (hash.remove(new String(parts.get(i))) != null) removed++;
            }
            if (hash.isEmpty()) hashes.remove(k);
        }
        channel.write(ByteBuffer.wrap((":" + removed + "\r\n").getBytes()));
    }

    private void hexists(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        String field = new String(parts.get(2));
        Map<String, byte[]> hash = hashes.get(k);
        int exists = (hash != null && hash.containsKey(field)) ? 1 : 0;
        channel.write(ByteBuffer.wrap((":" + exists + "\r\n").getBytes()));
    }

    private void hgetall(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        Map<String, byte[]> hash = hashes.get(k);
        if (hash == null || hash.isEmpty()) {
            channel.write(ByteBuffer.wrap("*0\r\n".getBytes()));
        } else {
            channel.write(ByteBuffer.wrap(("*" + hash.size() * 2 + "\r\n").getBytes()));
            for (Map.Entry<String, byte[]> entry : hash.entrySet()) {
                writeBulkString(channel, entry.getKey().getBytes());
                writeBulkString(channel, entry.getValue());
            }
        }
    }

    private void hlen(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (store.containsKey(k)) {
            channel.write(ByteBuffer.wrap(WRONGTYPE));
            return;
        }
        Map<String, byte[]> hash = hashes.get(k);
        int len = hash != null ? hash.size() : 0;
        channel.write(ByteBuffer.wrap((":" + len + "\r\n").getBytes()));
    }

    private void expire(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        int seconds;
        try {
            seconds = Integer.parseInt(new String(parts.get(2)));
        } catch (NumberFormatException e) {
            channel.write(ByteBuffer.wrap("-ERR value is not an integer or out of range\r\n".getBytes()));
            return;
        }
        if (store.containsKey(k) || hashes.containsKey(k)) {
            expires.put(k, System.currentTimeMillis() + seconds * 1000L);
            channel.write(ByteBuffer.wrap(":1\r\n".getBytes()));
        } else {
            channel.write(ByteBuffer.wrap(":0\r\n".getBytes()));
        }
    }

    private void ttl(SocketChannel channel, List<byte[]> parts) throws IOException {
        String k = new String(parts.get(1));
        isExpired(k);
        if (!store.containsKey(k) && !hashes.containsKey(k)) {
            channel.write(ByteBuffer.wrap(":-2\r\n".getBytes()));
        } else if (!expires.containsKey(k)) {
            channel.write(ByteBuffer.wrap(":-1\r\n".getBytes()));
        } else {
            long remaining = (expires.get(k) - System.currentTimeMillis()) / 1000;
            channel.write(ByteBuffer.wrap((":" + remaining + "\r\n").getBytes()));
        }
    }

    private void writeBulkString(SocketChannel channel, byte[] data) throws IOException {
        byte[] header = ("$" + data.length + "\r\n").getBytes();
        ByteBuffer response = ByteBuffer.allocate(header.length + data.length + 2);
        response.put(header).put(data).put((byte) '\r').put((byte) '\n');
        response.flip();
        channel.write(response);
    }
}