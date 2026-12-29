package com.easy.cd.terminal;

import lombok.Value;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

@Slf4j
abstract class TerminalFiles implements AutoCloseable {
    static final int MAX_ENTRIES = 5000;
    volatile boolean cancelled;
    volatile String temporary;

    @Value
    static class Entry {
        String name;
        String type;
        long size;
        long modified;
    }

    static class Failure extends RuntimeException {
        final int status;
        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    abstract String home() throws Exception;
    abstract List<Entry> list(String dir) throws Exception;
    abstract Entry stat(String path) throws Exception;
    abstract void mkdir(String path) throws Exception;
    abstract void read(String path, OutputStream out, long size) throws Exception;
    abstract void write(String path, InputStream in, long size) throws Exception;
    void checkPublish(boolean replace) { }
    abstract void publish(String temp, String path, boolean replace) throws Exception;
    abstract void remove(String temp) throws Exception;
    @Override public abstract void close();

    static String path(String raw) {
        if (raw == null || !raw.startsWith("/") || raw.length() > 4096) throw invalid();
        String path = raw.length() > 1 && raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        if (!"/".equals(path)) parts(path.substring(1));
        return path;
    }

    private static String[] parts(String relative) {
        if (relative == null || relative.length() > 4096) throw invalid();
        String[] parts = relative.split("/", -1);
        if (parts.length > 128) throw invalid();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part) || part.contains("\\")
                    || part.chars().anyMatch(Character::isISOControl)
                    || part.getBytes(StandardCharsets.UTF_8).length > 255) throw invalid();
        }
        return parts;
    }

    private static Failure invalid() {
        return new Failure(400, "路径或文件名无效");
    }

    static Failure metadataFailure() {
        return new Failure(422, "无法安全保留原文件的所有者、所属组或权限，已取消覆盖");
    }

    static Failure conflict() {
        return new Failure(409, "目标目录已有同名文件");
    }

    static String upload(TerminalFiles files, String directory, String relative, String policy,
                         InputStream in, long size, BooleanSupplier cancelled) throws Exception {
        String[] parts = parts(relative);
        String dir = path(directory);
        if (size < 0 || !("ask".equals(policy) || "rename".equals(policy) || "overwrite".equals(policy))) {
            throw new Failure(400, "上传参数无效");
        }
        if (!dir.endsWith("/")) dir += "/";
        path(dir + relative);
        for (int i = 0; i < parts.length - 1; i++) {
            String child = dir + parts[i];
            Entry found = files.stat(child);
            if (found == null) {
                try {
                    files.mkdir(child);
                } catch (Exception error) {
                    // 并发上传的另一个文件可能已经创建了同一层目录。
                    Entry created = files.stat(child);
                    if (created == null || !"directory".equals(created.type)) throw error;
                }
            } else if (!"directory".equals(found.type)) {
                throw new Failure(400, "子目录已被文件或链接占用");
            }
            dir = child + "/";
        }
        String name = parts[parts.length - 1];
        String target = dir + name;
        Entry existing = files.stat(target);
        boolean replace = existing != null && "overwrite".equals(policy);
        if (existing != null) {
            if ("rename".equals(policy)) {
                int dot = name.lastIndexOf('.');
                if (dot <= 0) dot = name.length();
                int n = 0;
                do {
                    if (++n > 100) throw new Failure(422, "同名文件过多，请更换文件名");
                    target = path(dir + name.substring(0, dot) + " (" + n + ")" + name.substring(dot));
                } while (files.stat(target) != null);
            } else if (!"file".equals(existing.type)) {
                throw new Failure(422, "不可覆盖目录、链接或特殊文件");
            } else if (!replace) throw conflict();
        }

        files.checkPublish(replace);
        String temp = dir + ".easy-cd-" + UUID.randomUUID() + ".part";
        try {
            files.temporary = temp;
            if (files.cancelled) throw new Failure(409, "上传已取消或终端已关闭");
            files.write(temp, in, size);
            if (files.cancelled || cancelled.getAsBoolean()) throw new Failure(409, "上传已取消或终端已关闭");
            files.publish(temp, target, replace);
            return target;
        } catch (Exception error) {
            try {
                // 主动取消会断开当前通道，临时文件由 TerminalFileSession 用新通道清理。
                if (!files.cancelled) files.remove(temp);
            } catch (Exception cleanup) {
                log.warn("清理上传临时文件失败: {}, cause={}", temp, cleanup.getClass().getSimpleName());
            }
            throw error;
        }
    }

    static void copy(InputStream in, OutputStream out, long expected) throws IOException {
        copy(in, out, expected, () -> { });
    }

    static void copy(InputStream in, OutputStream out, long expected, Runnable progress) throws IOException {
        byte[] buffer = new byte[32768];
        int count;
        while ((count = in.read(buffer)) != -1) {
            expected -= count;
            if (expected < 0 || Thread.currentThread().isInterrupted()) throw new IOException("传输长度异常或已取消");
            out.write(buffer, 0, count);
            progress.run();
        }
        if (expected != 0) throw new IOException("文件传输不完整");
    }
}
