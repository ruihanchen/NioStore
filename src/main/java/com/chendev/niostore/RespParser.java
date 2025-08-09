package com.chendev.niostore;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class RespParser {

    private static final int MAX_BULK_LENGTH = 1024 * 1024;
    private static final int MAX_LINE_LENGTH = 64; // control lines only; bulk data is read by length

    public static List<byte[]> parse(ByteBuffer buffer) {
        String header = readLine(buffer);
        if (header.isEmpty() || header.charAt(0) != '*') {
            throw new IllegalArgumentException("Protocol error: expected '*', got '"
                    + (header.isEmpty() ? "" : header.charAt(0)) + "'");
        }
        int count;
        try {
            count = Integer.parseInt(header.substring(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Protocol error: invalid multibulk length");
        }
        if (count > MAX_BULK_LENGTH) {
            throw new IllegalArgumentException("Protocol error: invalid multibulk length");
        }
        if (count <= 0) {
            return new ArrayList<>();
        }

        List<byte[]> parts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String lengthLine = readLine(buffer);
            if (lengthLine.isEmpty() || lengthLine.charAt(0) != '$') {
                throw new IllegalArgumentException("Protocol error: expected '$', got '"
                        + (lengthLine.isEmpty() ? "" : lengthLine.charAt(0)) + "'");
            }
            int len;
            try {
                len = Integer.parseInt(lengthLine.substring(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Protocol error: invalid bulk length");
            }
            if (len < 0 || len > MAX_BULK_LENGTH) {
                throw new IllegalArgumentException("Protocol error: invalid bulk length");
            }
            byte[] data = new byte[len];
            buffer.get(data);
            buffer.get(); buffer.get();
            parts.add(data);
        }
        return parts;
    }

    private static String readLine(ByteBuffer buffer) {
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (sb.length() > MAX_LINE_LENGTH) {
                throw new IllegalArgumentException("Protocol error: line too long");
            }
            byte b = buffer.get();
            if (b == '\r') {
                buffer.get();
                return sb.toString();
            }
            sb.append((char) b);
        }
    }
}