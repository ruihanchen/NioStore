package com.chendev.niostore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class VirtualThreadServer implements Server {

    private static final Logger logger = LoggerFactory.getLogger(VirtualThreadServer.class);

    private final int port;
    private final CommandDispatcher dispatcher;
    private volatile boolean running;
    private ServerSocketChannel serverChannel;

    public VirtualThreadServer(int port, CommandDispatcher dispatcher) {
        this.port = port;
        this.dispatcher = dispatcher;
    }

    @Override
    public void start() throws IOException {
        serverChannel = ServerSocketChannel.open();
        serverChannel.bind(new InetSocketAddress(port));
        // blocking mode (default) — dispatch() needs SocketChannel, not Socket
        running = true;
        Thread.ofVirtual().name("vt-accept").start(this::acceptLoop);
        Thread.ofVirtual().name("vt-sweep").start(this::sweepLoop);
    }

    @Override
    public void stop() throws IOException {
        running = false;
        if (serverChannel != null) serverChannel.close();
    }

    private void acceptLoop() {
        while (running) {
            try {
                SocketChannel client = serverChannel.accept();
                Thread.ofVirtual().start(() -> handleClient(client));
            } catch (IOException e) {
                if (running) logger.error("accept error", e);
            }
        }
    }

    private void sweepLoop() {
        while (running) {
            try {
                Thread.sleep(100);
                dispatcher.removeExpiredKeys();
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void handleClient(SocketChannel channel) {
        try (channel) {
            ByteBuffer buffer = ByteBuffer.allocate(4096);
            while (channel.isOpen()) {
                int n = channel.read(buffer);
                if (n == -1) break;

                buffer.flip();
                while (buffer.hasRemaining()) {
                    buffer.mark();
                    try {
                        List<byte[]> parts = RespParser.parse(buffer);
                        if (!parts.isEmpty()) {
                            dispatcher.dispatch(channel, parts);
                        }
                    } catch (BufferUnderflowException e) {
                        buffer.reset();
                        break;
                    } catch (IllegalArgumentException e) {
                        channel.write(ByteBuffer.wrap(("-ERR " + e.getMessage() + "\r\n").getBytes()));
                        return;
                    }
                }
                buffer.compact();
            }
        } catch (IOException e) {
            logger.debug("client error", e);
        }
    }
}