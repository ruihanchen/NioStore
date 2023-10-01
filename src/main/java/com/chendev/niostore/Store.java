package com.chendev.niostore;

import java.util.HashMap;
import java.util.Map;

public class Store {

    private final Map<String, byte[]> strings = new HashMap<>();
    private final Map<String, Map<String, byte[]>> hashes = new HashMap<>();
    private final Map<String, Long> expires = new HashMap<>();

    public Map<String, byte[]> strings() {
        return strings;
    }

    public Map<String, Map<String, byte[]>> hashes() {
        return hashes;
    }

    public Map<String, Long> expires() {
        return expires;
    }
}