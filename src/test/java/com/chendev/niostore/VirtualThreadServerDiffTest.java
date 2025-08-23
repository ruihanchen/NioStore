package com.chendev.niostore;

class VirtualThreadServerDiffTest extends RedisDiffTest {
    @Override
    Server createServer(int port, CommandDispatcher dispatcher) {
        return new VirtualThreadServer(port, dispatcher);
    }
}