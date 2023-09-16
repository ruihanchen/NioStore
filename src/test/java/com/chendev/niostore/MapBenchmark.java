package com.chendev.niostore;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MapBenchmark {
    public static void main(String[] args) {
        int n = 1_000_000;

        Map<String, byte[]> hm = new HashMap<>();
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            hm.put("key" + i, new byte[]{1});
        }
        long hmTime = System.nanoTime() - start;

        Map<String, byte[]> chm = new ConcurrentHashMap<>();
        start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            chm.put("key" + i, new byte[]{1});
        }
        long chmTime = System.nanoTime() - start;

        System.out.println("HashMap:           " + hmTime / 1_000_000 + " ms");
        System.out.println("ConcurrentHashMap: " + chmTime / 1_000_000 + " ms");
    }
}