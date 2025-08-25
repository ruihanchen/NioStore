package com.chendev.niostore;

import java.io.IOException;

public class BenchmarkRunner {

    public static void main(String[] args) throws Exception {
        String type = args.length > 0 ? args[0] : "nio";
        long latency = args.length > 1 ? Long.parseLong(args[1]) : 0;

        Store store = new Store();
        CommandDispatcher dispatcher = new CommandDispatcher(store, latency);

        Server server;
        if ("vt".equals(type)) {
            server = new VirtualThreadServer(6379, dispatcher);
        } else {
            server = new NioServer(6379, dispatcher);
        }

        server.start();
        System.out.println(type + " server listening on 6379, latency=" + latency + "ms");
        // VirtualThreadServer's threads are all daemon; nothing else keeps the JVM up
        Thread.sleep(Long.MAX_VALUE);
    }
}