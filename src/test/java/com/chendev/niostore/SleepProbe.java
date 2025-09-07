package com.chendev.niostore;

public class SleepProbe {

    public static void main(String[] args) throws Exception {
        int runs = 100;

        long total = 0;
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            Thread.sleep(10);
            total += System.nanoTime() - start;
        }
        System.out.printf("platform: %.2fms%n", total / runs / 1_000_000.0);

        long[] vtTotal = {0};
        Thread vt = Thread.ofVirtual().start(() -> {
            for (int i = 0; i < runs; i++) {
                long start = System.nanoTime();
                try { Thread.sleep(10); } catch (InterruptedException e) { break; }
                vtTotal[0] += System.nanoTime() - start;
            }
        });
        vt.join();
        System.out.printf("virtual:  %.2fms%n", vtTotal[0] / runs / 1_000_000.0);
    }
}