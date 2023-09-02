package com.chendev.niostore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class NioServer {

    private static final Map<String, byte[]> store = new HashMap<>();
    private static final Map<String, Map<String, byte[]>> hashes = new HashMap<>();

    public static void main(String[] args) throws IOException {
        ServerSocketChannel serverChannel = ServerSocketChannel.open();
        serverChannel.bind(new InetSocketAddress(6379));
        serverChannel.configureBlocking(false);

        Selector selector = Selector.open();
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);
        System.out.println("listening on port 6379");

        while (true) {
            selector.select();
            Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
            while (keys.hasNext()) {
                SelectionKey key = keys.next();
                keys.remove();

                if (key.isAcceptable()) {
                    handleAccept(serverChannel, selector);
                } else if (key.isReadable()) {
                    handleRead(key);
                }
            }
        }
    }

    private static void handleAccept(ServerSocketChannel serverChannel, Selector selector) throws IOException {
        SocketChannel client = serverChannel.accept();
        client.configureBlocking(false);
        Connection conn = new Connection(client);
        client.register(selector, SelectionKey.OP_READ, conn);
        System.out.println("client connected");
    }

    private static void handleRead(SelectionKey key) throws IOException {
        Connection conn = (Connection) key.attachment();
        SocketChannel channel = conn.getChannel();
        ByteBuffer buffer = conn.getBuffer();

        int bytesRead = channel.read(buffer);

        if (bytesRead == -1) {
            channel.close(); // else the selector keeps firing on the dead channel
            return;
        }

        buffer.flip();

        while (buffer.hasRemaining()) {
            buffer.mark();
            try {
                List<byte[]> parts = RespParser.parse(buffer);

                String command = new String(parts.get(0)).toUpperCase();
                System.out.println(command);

                if (command.equals("PING")) {
                    channel.write(ByteBuffer.wrap("+PONG\r\n".getBytes()));
                } else if (command.equals("ECHO")) {
                    if (parts.size() < 2) {
                        channel.write(ByteBuffer.wrap("-ERR wrong number of arguments\r\n".getBytes()));
                    } else {
                        writeBulkString(channel, parts.get(1));
                    }
                } else if (command.equals("SET")) {
                    store.put(new String(parts.get(1)), parts.get(2));
                    channel.write(ByteBuffer.wrap("+OK\r\n".getBytes()));
                } else if (command.equals("GET")) {
                    byte[] value = store.get(new String(parts.get(1)));
                    if (value == null) {
                        channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
                    } else {
                        writeBulkString(channel, value);
                    }
                } else if (command.equals("DEL")) {
                    int removed = store.remove(new String(parts.get(1))) != null ? 1 : 0;
                    channel.write(ByteBuffer.wrap((":" + removed + "\r\n").getBytes()));
                } else if (command.equals("INCR")) {
                    String k = new String(parts.get(1));
                    byte[] raw = store.get(k);
                    // TODO: handle non-integer values
                    long value = raw == null ? 0 : Long.parseLong(new String(raw));
                    value++;
                    store.put(k, String.valueOf(value).getBytes());
                    channel.write(ByteBuffer.wrap((":" + value + "\r\n").getBytes()));
                } else if (command.equals("MGET")) {
                    int numKeys = parts.size() - 1;
                    channel.write(ByteBuffer.wrap(("*" + numKeys + "\r\n").getBytes()));
                    for (int i = 1; i < parts.size(); i++) {
                        byte[] value = store.get(new String(parts.get(i)));
                        if (value == null) {
                            channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
                        } else {
                            writeBulkString(channel, value);
                        }
                    }
                } else if (command.equals("MSET")) {
                    for (int i = 1; i < parts.size(); i += 2) {
                        store.put(new String(parts.get(i)), parts.get(i + 1));
                    }
                    channel.write(ByteBuffer.wrap("+OK\r\n".getBytes()));
                } else if (command.equals("HSET")) {
                    String k = new String(parts.get(1));
                    Map<String, byte[]> hash = hashes.computeIfAbsent(k, x -> new HashMap<>());
                    int added = 0;
                    for (int i = 2; i < parts.size(); i += 2) {
                        String field = new String(parts.get(i));
                        if (!hash.containsKey(field)) added++;
                        hash.put(field, parts.get(i + 1));
                    }
                    channel.write(ByteBuffer.wrap((":" + added + "\r\n").getBytes()));
                } else if (command.equals("HGET")) {
                    String k = new String(parts.get(1));
                    String field = new String(parts.get(2));
                    Map<String, byte[]> hash = hashes.get(k);
                    byte[] value = hash != null ? hash.get(field) : null;
                    if (value == null) {
                        channel.write(ByteBuffer.wrap("$-1\r\n".getBytes()));
                    } else {
                        writeBulkString(channel, value);
                    }
                } else if (command.equals("HDEL")) {
                    String k = new String(parts.get(1));
                    Map<String, byte[]> hash = hashes.get(k);
                    int removed = 0;
                    if (hash != null) {
                        for (int i = 2; i < parts.size(); i++) {
                            if (hash.remove(new String(parts.get(i))) != null) removed++;
                        }
                    }
                    channel.write(ByteBuffer.wrap((":" + removed + "\r\n").getBytes()));
                } else if (command.equals("HEXISTS")) {
                    String k = new String(parts.get(1));
                    String field = new String(parts.get(2));
                    Map<String, byte[]> hash = hashes.get(k);
                    int exists = (hash != null && hash.containsKey(field)) ? 1 : 0;
                    channel.write(ByteBuffer.wrap((":" + exists + "\r\n").getBytes()));
                } else if (command.equals("HGETALL")) {
                    String k = new String(parts.get(1));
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
                } else if (command.equals("HLEN")) {
                    String k = new String(parts.get(1));
                    Map<String, byte[]> hash = hashes.get(k);
                    int len = hash != null ? hash.size() : 0;
                    channel.write(ByteBuffer.wrap((":" + len + "\r\n").getBytes()));
                } else {
                    channel.write(ByteBuffer.wrap("-ERR unknown command\r\n".getBytes()));
                }
            } catch (BufferUnderflowException e) {
                buffer.reset(); // only got half a command, wait for the rest
                break;
            }
        }

        buffer.compact();
    }

    private static void writeBulkString(SocketChannel channel, byte[] data) throws IOException {
        byte[] header = ("$" + data.length + "\r\n").getBytes();
        ByteBuffer response = ByteBuffer.allocate(header.length + data.length + 2);
        response.put(header).put(data).put((byte) '\r').put((byte) '\n');
        response.flip();
        channel.write(response);
    }
}