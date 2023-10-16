package com.chendev.niostore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NioServer {

    private static final Logger logger = LoggerFactory.getLogger(NioServer.class);
    private static CommandDispatcher dispatcher;

    public static void main(String[] args) throws IOException {
        Store store = new Store();
        dispatcher = new CommandDispatcher(store);

        ServerSocketChannel serverChannel = ServerSocketChannel.open();
        serverChannel.bind(new InetSocketAddress(6379));
        serverChannel.configureBlocking(false);

        Selector selector = Selector.open();
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);
        logger.info("listening on port 6379");

        while (true) {
            selector.select(100);
            Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
            while (keys.hasNext()) {
                SelectionKey key = keys.next();
                keys.remove();

                if (key.isAcceptable()) {
                    handleAccept(serverChannel, selector);
                } else if (key.isReadable()) {
                    try {
                        handleRead(key);
                    } catch (Exception e) {
                        logger.error("client error", e);
                        key.channel().close();
                    }
                }
            }

            dispatcher.removeExpiredKeys();
        }
    }

    private static void handleAccept(ServerSocketChannel serverChannel, Selector selector) throws IOException {
        SocketChannel client = serverChannel.accept();
        client.configureBlocking(false);
        Connection conn = new Connection(client);
        client.register(selector, SelectionKey.OP_READ, conn);
        logger.info("client connected");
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
                if (!parts.isEmpty()) {
                    dispatcher.dispatch(channel, parts);
                }
            } catch (BufferUnderflowException e) {
                buffer.reset(); // only got half a command, wait for the rest
                break;
            } catch (IllegalArgumentException e) {
                logger.warn("malformed input: {}", e.getMessage());
                channel.write(ByteBuffer.wrap(("-ERR " + e.getMessage() + "\r\n").getBytes()));
                channel.close();
                return;
            }
        }

        buffer.compact();
    }
}