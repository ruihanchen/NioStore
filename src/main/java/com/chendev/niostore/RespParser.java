package com.chendev.niostore;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class RespParser {

    public static List<byte[]> parse(ByteBuffer buffer) {
        String header = readLine(buffer);
        int count = Integer.parseInt(header.substring(1));

        List<byte[]> parts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String lengthLine = readLine(buffer);
            int len = Integer.parseInt(lengthLine.substring(1));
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
            byte b = buffer.get();
            if (b == '\r') {
                buffer.get();
                return sb.toString();
            }
            sb.append((char) b);
        }
    }
}