package com.chendev.niostore;

import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;

public class Connection {

    private final SocketChannel channel;
    private final ByteBuffer buffer;

    public Connection(SocketChannel channel) {
        this.channel = channel;
        this.buffer = ByteBuffer.allocate(4096);
    }

    public SocketChannel getChannel() {
        return channel;
    }

    public ByteBuffer getBuffer() {
        return buffer;
    }
}