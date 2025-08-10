package com.chendev.niostore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NioServer implements Server {

    private static final Logger logger = LoggerFactory.getLogger(NioServer.class);

    private final int port;
    private final CommandDispatcher dispatcher;
    private volatile boolean running;
    private Thread eventLoop;
    private ServerSocketChannel serverChannel;
    private Selector selector;

    public NioServer(int port, CommandDispatcher dispatcher) {
        this.port = port;
        this.dispatcher = dispatcher;
    }

    @Override
    public void start() throws IOException {
        serverChannel = ServerSocketChannel.open();
        serverChannel.bind(new InetSocketAddress(port));
        serverChannel.configureBlocking(false);

        selector = Selector.open();
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);
        logger.info("listening on port {}", port);

        // port is live after bind, no need to wait for the loop thread to be scheduled
        running = true;
        eventLoop = new Thread(this::run, "nio-event-loop");
        eventLoop.start();
    }

    @Override
    public void stop() throws IOException {
        if (eventLoop == null) return;
        running = false;
        selector.wakeup(); // select has a 100ms timeout anyway, this just makes stop prompt
        try {
            eventLoop.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (eventLoop.isAlive()) {
            logger.warn("event loop did not terminate within 2s");
        }
    }

    private void run() {
        try {
            while (running) {
                try {
                    selector.select(100);
                    Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
                    while (keys.hasNext()) {
                        SelectionKey key = keys.next();
                        keys.remove();

                        if (key.isAcceptable()) {
                            handleAccept();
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
                } catch (IOException e) {
                    if (running) logger.error("event loop error", e);
                }
            }
        } finally {
            closeAll();
        }
    }

    // this thread owns the selector and every channel registered with it,
    // so it is also the thread that closes them. stop() only signals and waits.
    private void closeAll() {
        for (SelectionKey key : new ArrayList<>(selector.keys())) {
            try {
                key.channel().close();
            } catch (IOException e) {
                logger.debug("close failed on shutdown", e);
            }
        }
        try {
            selector.close();
        } catch (IOException e) {
            logger.debug("selector close failed on shutdown", e);
        }
    }

    private void handleAccept() throws IOException {
        SocketChannel client = serverChannel.accept();
        if (client == null) return; // spurious wakeup or connection reset before accept
        client.configureBlocking(false);
        Connection conn = new Connection(client);
        client.register(selector, SelectionKey.OP_READ, conn);
        logger.info("client connected");
    }

    private void handleRead(SelectionKey key) throws IOException {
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

    public static void main(String[] args) throws IOException {
        Store store = new Store();
        CommandDispatcher dispatcher = new CommandDispatcher(store);
        Server server = new NioServer(6379, dispatcher);
        server.start();
        // the event loop thread is non-daemon, so the JVM stays up after main returns
    }
}