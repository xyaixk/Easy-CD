package com.easy.cd.deploy.queue;

import lombok.Value;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Consumer;

/**
 * 任务日志上下文（ThreadLocal）
 * 队列 worker 线程执行任务前绑定，SshExecutor 在任务线程内执行命令时
 * 输出仅写入内存，由后台批量刷库。诊断和终态等待旧批次完成，避免过期日志覆盖。
 */
@Slf4j
public class TaskLogContext {

    private static final ThreadLocal<TaskLogContext> CURRENT = new ThreadLocal<>();

    /** 单条输出块最大长度，超出截断，防止 docker 大量输出撑爆日志 */
    private static final int MAX_BLOCK_LENGTH = 20_000;

    /** 日志总长度上限（约 1MB），超出后不再追加 */
    private static final int MAX_TOTAL_LENGTH = 1_000_000;
    private static final int COMPENSATION_RESERVE = 32_000;
    private static final int SAVE_ATTEMPTS = 3;
    private static final String TRUNCATED = "\n...[日志超长，部分输出已截断]...\n";

    private final StringBuilder buffer = new StringBuilder();
    private final Object writeLock = new Object();
    private final Consumer<String> flusher;
    private int revision;
    private boolean dirty;
    private boolean finished;
    private boolean truncated = false;
    private boolean deferUntilTaskEnd;

    public TaskLogContext(Consumer<String> flusher) {
        this.flusher = flusher;
    }

    public static void bind(TaskLogContext context) {
        CURRENT.set(context);
    }

    public static void unbind() {
        CURRENT.remove();
    }

    public static boolean active() {
        return CURRENT.get() != null;
    }

    /**
     * 追加一段日志（自动补换行）并刷库；当前线程未绑定上下文时静默忽略
     */
    public static void append(String block) {
        stream(block);
        TaskLogContext context = CURRENT.get();
        if (context != null) context.flushPending();
    }

    public static void stream(String block) {
        TaskLogContext context = CURRENT.get();
        if (context != null && block != null) {
            try {
                context.doAppend(block);
            } catch (RuntimeException e) {
                // 包括命令头和退出码在内的所有输出都不能改变 SSH 的成功或重试判定。
                log.warn("任务日志追加失败，已跳过当前输出: {}", e.getClass().getSimpleName());
            }
        }
    }

    private synchronized void doAppend(String block) {
        if (truncated) {
            return;
        }
        block = DeployLogSanitizer.mask(block);
        String trimmed = block.length() > MAX_BLOCK_LENGTH
                ? block.substring(0, prefixEnd(block, MAX_BLOCK_LENGTH)) + "\n...[输出过长已截断]..."
                : block;
        int remaining = MAX_TOTAL_LENGTH - buffer.length() - TRUNCATED.length();
        if (trimmed.length() + 1 > remaining) {
            buffer.append(trimmed, 0, prefixEnd(trimmed, remaining)).append(TRUNCATED);
            truncated = true;
        } else {
            buffer.append(trimmed);
            if (!trimmed.endsWith("\n")) {
                buffer.append('\n');
            }
        }
        dirty = true;
    }

    private static int prefixEnd(CharSequence source, int limit) {
        int end = Math.min(source.length(), limit);
        return end > 0 && Character.isHighSurrogate(source.charAt(end - 1)) ? end - 1 : end;
    }

    /** 整个故障现场一次提交，不受普通命令单块上限影响。 */
    public static void saveDiagnostics(String snapshot) {
        String safeSnapshot = DeployLogSanitizer.mask(snapshot);
        int limit = MAX_TOTAL_LENGTH - COMPENSATION_RESERVE - TRUNCATED.length();
        if (safeSnapshot.length() > limit) {
            int start = safeSnapshot.length() - limit + TRUNCATED.length();
            if (Character.isLowSurrogate(safeSnapshot.charAt(start))) start++;
            safeSnapshot = TRUNCATED + safeSnapshot.substring(start);
        }
        TaskLogContext context = CURRENT.get();
        if (context == null || context.flusher == null) {
            log.error("未绑定任务日志，故障现场转存本地：\n{}", safeSnapshot);
            return;
        }
        synchronized (context.writeLock) {
            context.persistSnapshot(safeSnapshot);
        }
    }

    private synchronized String addSnapshot(String snapshot) {
        int prefixLimit = MAX_TOTAL_LENGTH - COMPENSATION_RESERVE - snapshot.length();
        if (buffer.length() > prefixLimit) {
            buffer.setLength(prefixEnd(buffer, prefixLimit - TRUNCATED.length()));
            buffer.append(TRUNCATED);
            revision++;
        }
        truncated = false;
        buffer.append(snapshot);
        dirty = false;
        return buffer.toString();
    }

    private void persistSnapshot(String snapshot) {
        String content = addSnapshot(snapshot);
        for (int attempt = 1; attempt <= SAVE_ATTEMPTS; attempt++) {
            try {
                flusher.accept(content);
                doAppend("[故障日志] 已持久化");
                return;
            } catch (RuntimeException e) {
                log.warn("故障日志持久化失败 ({}/{}): {}", attempt, SAVE_ATTEMPTS, e.getClass().getSimpleName());
            }
        }
        deferUntilTaskEnd = true;
        doAppend("[故障日志] 持久化失败，已转存本地日志，继续执行补偿");
        log.error("故障日志持久化失败，继续执行补偿。故障现场：\n{}", snapshot);
    }

    void flushPending() {
        synchronized (writeLock) {
            if (flusher == null || deferUntilTaskEnd || finished) return;
            String content;
            synchronized (this) {
                if (!dirty) return;
                content = buffer.toString();
                dirty = false;
            }
            try {
                flusher.accept(content);
            } catch (RuntimeException e) {
                log.warn("任务日志增量写入失败，终态更新时将再次写入: {}", e.getClass().getSimpleName());
            }
        }
    }

    String finish() {
        synchronized (writeLock) {
            finished = true;
            return content();
        }
    }

    /** 偏移量以 UTF-16 计数，与浏览器 String.length 一致。历史被截断时从头同步。 */
    public synchronized Slice slice(int expectedRevision, int offset, int limit) {
        if (limit < 2) throw new IllegalArgumentException("分片长度过小");
        boolean reset = expectedRevision != revision || offset < 0 || offset > buffer.length()
                || (offset < buffer.length() && Character.isLowSurrogate(buffer.charAt(offset)));
        int start = reset ? 0 : offset;
        int end = start + Math.min(limit, buffer.length() - start);
        if (end < buffer.length()) end = prefixEnd(buffer, end);
        return new Slice(revision, start, buffer.substring(start, end), reset, end < buffer.length());
    }

    @Value
    public static class Slice {
        int revision;
        int offset;
        String text;
        boolean reset;
        boolean more;
    }

    public synchronized String content() {
        return buffer.toString();
    }
}
