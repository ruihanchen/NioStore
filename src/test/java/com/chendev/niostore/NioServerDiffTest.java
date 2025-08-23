package com.chendev.niostore;

class NioServerDiffTest extends RedisDiffTest {
    @Override
    Server createServer(int port, CommandDispatcher dispatcher) {
        return new NioServer(port, dispatcher);
    }
}