package com.chendev.niostore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class NioServer {

    private static final Map<String, byte[]> store = new HashMap<>();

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
        client.register(selector, SelectionKey.OP_READ);
        System.out.println("client connected");
    }

    private static void handleRead(SelectionKey key) throws IOException {
        SocketChannel channel = (SocketChannel) key.channel();
        ByteBuffer buffer = ByteBuffer.allocate(1024);
        int bytesRead = channel.read(buffer);

        if (bytesRead == -1) {
            channel.close(); // else the selector keeps firing on the dead channel
            return;
        }

        buffer.flip();

        String header = readLine(buffer);
        int count = Integer.parseInt(header.substring(1));

        List<byte[]> parts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String lengthLine = readLine(buffer);
            int len = Integer.parseInt(lengthLine.substring(1));
            byte[] data = new byte[len];
            buffer.get(data);
            buffer.get(); buffer.get();
            parts.add(data);
        }

        String command = new String(parts.get(0)).toUpperCase();
        System.out.println(command);

        if (command.equals("PING")) {
            channel.write(ByteBuffer.wrap("+PONG\r\n".getBytes()));
        } else if (command.equals("ECHO")) {
            writeBulkString(channel, parts.get(1));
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
        } else {
            channel.write(ByteBuffer.wrap("-ERR unknown command\r\n".getBytes()));
        }
    }

    private static String readLine(ByteBuffer buffer) {
        StringBuilder sb = new StringBuilder();
        while (buffer.hasRemaining()) {
            byte b = buffer.get();
            if (b == '\r') {
                buffer.get();
                return sb.toString();
            }
            sb.append((char) b);
        }
        return sb.toString();
    }

    private static void writeBulkString(SocketChannel channel, byte[] data) throws IOException {
        byte[] header = ("$" + data.length + "\r\n").getBytes();
        ByteBuffer response = ByteBuffer.allocate(header.length + data.length + 2);
        response.put(header).put(data).put((byte) '\r').put((byte) '\n');
        response.flip();
        channel.write(response);
    }
}