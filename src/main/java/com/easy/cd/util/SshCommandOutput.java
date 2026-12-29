package com.easy.cd.util;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 交替读取两个 SSH 输出流；诊断命令仅保留有界的完整行尾部。 */
@Slf4j
final class SshCommandOutput {

    private final Buffer stdout;
    private final Buffer stderr;
    private boolean timedOut;

    SshCommandOutput(int maxOutputBytes) {
        this(maxOutputBytes, null);
    }

    SshCommandOutput(int maxOutputBytes, Consumer<String> listener) {
        this(maxOutputBytes, listener, listener);
    }

    SshCommandOutput(int maxOutputBytes, Consumer<String> stdoutLine, Consumer<String> stderrLine) {
        stdout = new Buffer(maxOutputBytes, stdoutLine);
        stderr = new Buffer(maxOutputBytes, stderrLine);
    }

    boolean read(InputStream in, InputStream err, BooleanSupplier closed, int timeoutMs)
            throws IOException, InterruptedException {
        byte[] chunk = new byte[8192];
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            // 每轮每个流最多读一块，避免持续输出导致另一个流和超时检查一直等不到。
            boolean readOut = stdout.readChunk(in, chunk);
            boolean readErr = stderr.readChunk(err, chunk);
            if (closed.getAsBoolean() && in.available() == 0 && err.available() == 0) {
                stdout.finishLine();
                stderr.finishLine();
                return true;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                timedOut = true;
                return false;
            }
            if (!readOut && !readErr) {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            }
        }
    }

    String stdout() throws UnsupportedEncodingException { return stdout.text(timedOut); }
    String stderr() throws UnsupportedEncodingException { return stderr.text(timedOut); }
    boolean isTruncated() { return stdout.truncated || stderr.truncated; }

    private static final class Buffer {
        private final ByteArrayOutputStream full;
        private final Lines lines;
        private final byte[] tail;
        private int size;
        private int next;
        private boolean truncated;
        private boolean partialHead;

        Buffer(int limit, Consumer<String> listener) {
            full = limit == 0 ? new ByteArrayOutputStream() : null;
            tail = limit == 0 ? null : new byte[limit];
            lines = listener == null ? null : new Lines(listener);
        }

        void finishLine() {
            if (lines != null) lines.emit();
        }

        boolean readChunk(InputStream in, byte[] chunk) throws IOException {
            int available = in.available();
            if (available == 0) return false;
            int count = in.read(chunk, 0, Math.min(available, chunk.length));
            if (count <= 0) return false;
            if (lines != null) lines.accept(chunk, count);
            if (full != null) {
                full.write(chunk, 0, count);
                return true;
            }
            for (int offset = 0; offset < count; ) {
                int length = Math.min(count - offset, tail.length - next);
                if (size == tail.length) {
                    truncated = true;
                    partialHead = tail[next + length - 1] != '\n';
                }
                System.arraycopy(chunk, offset, tail, next, length);
                offset += length;
                next = (next + length) % tail.length;
                size = Math.min(tail.length, size + length);
            }
            return true;
        }

        String text(boolean timedOut) throws UnsupportedEncodingException {
            if (full != null) return full.toString("UTF-8");
            byte[] data = tail;
            if (truncated && next != 0) {
                data = new byte[size];
                System.arraycopy(tail, next, data, 0, size - next);
                System.arraycopy(tail, 0, data, size - next, next);
            }

            // 丢弃首尾残行：半个 JSON 不能解析，且丢掉凭据键名后脱敏器无法识别残留值。
            int start = 0;
            int end = size;
            if (partialHead) {
                while (start < end && data[start] != '\n') start++;
                if (start < end) start++;
            }
            if (timedOut) {
                while (end > start && data[end - 1] != '\n') end--;
            }
            return new String(data, start, end - start, StandardCharsets.UTF_8);
        }
    }

    // 每个通道单独按字节拼行，避免 UTF-8 字符或敏感参数跨包时被拆开。
    private static final class Lines {
        private final Consumer<String> listener;
        private final byte[] line = new byte[64 * 1024];
        private int size;
        private boolean overflow;

        Lines(Consumer<String> listener) {
            this.listener = listener;
        }

        void accept(byte[] data, int count) {
            for (int i = 0; i < count; i++) {
                byte b = data[i];
                if (b == '\r' || b == '\n') {
                    emit();
                } else if (size < line.length) {
                    line[size++] = b;
                } else {
                    overflow = true;
                }
            }
        }

        void emit() {
            if (size == 0) return;
            try {
                listener.accept(overflow ? "...[单行过长已截断]..." : new String(line, 0, size, StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                log.warn("SSH 日志回调失败，命令继续执行: {}", e.getClass().getSimpleName());
            } finally {
                size = 0;
                overflow = false;
            }
        }
    }
}
