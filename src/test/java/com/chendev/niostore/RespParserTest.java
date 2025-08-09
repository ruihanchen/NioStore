package com.chendev.niostore;

import org.junit.jupiter.api.Test;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RespParserTest {

    @Test
    void parseSingleCommand() {
        ByteBuffer buffer = ByteBuffer.wrap("*1\r\n$4\r\nPING\r\n".getBytes());
        List<byte[]> parts = RespParser.parse(buffer);

        assertThat(parts).hasSize(1);
        assertThat(parts.get(0)).isEqualTo("PING".getBytes());
    }

    @Test
    void parseCommandWithArgument() {
        ByteBuffer buffer = ByteBuffer.wrap("*2\r\n$4\r\nECHO\r\n$5\r\nhello\r\n".getBytes());
        List<byte[]> parts = RespParser.parse(buffer);

        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).isEqualTo("ECHO".getBytes());
        assertThat(parts.get(1)).isEqualTo("hello".getBytes());
    }

    @Test
    void parseCommandWithMultipleArgs() {
        ByteBuffer buffer = ByteBuffer.wrap("*3\r\n$3\r\nSET\r\n$3\r\nkey\r\n$5\r\nvalue\r\n".getBytes());
        List<byte[]> parts = RespParser.parse(buffer);

        assertThat(parts).hasSize(3);
        assertThat(parts.get(0)).isEqualTo("SET".getBytes());
        assertThat(parts.get(1)).isEqualTo("key".getBytes());
        assertThat(parts.get(2)).isEqualTo("value".getBytes());
    }

    @Test
    void rejectNonArrayPrefix() {
        ByteBuffer buf = ByteBuffer.wrap("GARBAGE\r\n".getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectInvalidArrayCount() {
        ByteBuffer buf = ByteBuffer.wrap("*abc\r\n".getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nonPositiveCountReturnsEmpty() {
        assertThat(RespParser.parse(ByteBuffer.wrap("*0\r\n".getBytes()))).isEmpty();
        assertThat(RespParser.parse(ByteBuffer.wrap("*-1\r\n".getBytes()))).isEmpty();
    }

    @Test
    void rejectNonBulkPrefix() {
        ByteBuffer buf = ByteBuffer.wrap("*1\r\n+OK\r\n".getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectNegativeBulkLength() {
        ByteBuffer buf = ByteBuffer.wrap("*1\r\n$-1\r\n".getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void incompleteFrameThrowsUnderflow() {
        ByteBuffer buf = ByteBuffer.wrap("*1\r\n$4\r\nPI".getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(BufferUnderflowException.class);
    }

    @Test
    void rejectOverlongControlLine() {
        StringBuilder header = new StringBuilder("*");
        for (int i = 0; i < 100; i++) header.append('9');
        header.append("\r\n");
        ByteBuffer buf = ByteBuffer.wrap(header.toString().getBytes());
        assertThatThrownBy(() -> RespParser.parse(buf))
                .isInstanceOf(IllegalArgumentException.class);
    }
}