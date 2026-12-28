package com.easy.cd.deploy.queue;

import lombok.extern.slf4j.Slf4j;

import java.util.function.Consumer;

/**
 * 任务日志上下文（ThreadLocal）
 * 队列 worker 线程执行任务前绑定，SshExecutor 在任务线程内执行命令时
 * 将命令与输出追加进来，每次追加后通过 flusher 回调增量刷库。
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
    private final Consumer<String> flusher;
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
        TaskLogContext context = CURRENT.get();
        if (context == null || block == null) {
            return;
        }
        context.doAppend(DeployLogSanitizer.mask(block));
    }

    private synchronized void doAppend(String block) {
        if (truncated) {
            return;
        }
        String trimmed = block.length() > MAX_BLOCK_LENGTH
                ? block.substring(0, MAX_BLOCK_LENGTH) + "\n...[输出过长已截断]..."
                : block;
        int remaining = MAX_TOTAL_LENGTH - buffer.length() - TRUNCATED.length();
        if (trimmed.length() + 1 > remaining) {
            buffer.append(trimmed, 0, Math.min(remaining, trimmed.length())).append(TRUNCATED);
            truncated = true;
        } else {
            buffer.append(trimmed);
            if (!trimmed.endsWith("\n")) {
                buffer.append('\n');
            }
        }
        flush();
    }

    /** 整个故障现场一次提交，不受普通命令单块上限影响。 */
    public static void saveDiagnostics(String snapshot) {
        String safeSnapshot = DeployLogSanitizer.mask(snapshot);
        int limit = MAX_TOTAL_LENGTH - COMPENSATION_RESERVE - TRUNCATED.length();
        if (safeSnapshot.length() > limit) {
            safeSnapshot = TRUNCATED + safeSnapshot.substring(safeSnapshot.length() - limit + TRUNCATED.length());
        }
        TaskLogContext context = CURRENT.get();
        if (context == null || context.flusher == null) {
            log.error("未绑定任务日志，故障现场转存本地：\n{}", safeSnapshot);
            return;
        }
        context.persistSnapshot(safeSnapshot);
    }

    private synchronized void persistSnapshot(String snapshot) {
        int prefixLimit = MAX_TOTAL_LENGTH - COMPENSATION_RESERVE - snapshot.length();
        if (buffer.length() > prefixLimit) {
            buffer.setLength(prefixLimit - TRUNCATED.length());
            buffer.append(TRUNCATED);
        }
        truncated = false;
        buffer.append(snapshot);
        String content = buffer.toString();
        for (int attempt = 1; attempt <= SAVE_ATTEMPTS; attempt++) {
            try {
                flusher.accept(content);
                buffer.append("[故障日志] 已持久化\n");
                return;
            } catch (RuntimeException e) {
                log.warn("故障日志持久化失败 ({}/{}): {}", attempt, SAVE_ATTEMPTS, e.getClass().getSimpleName());
            }
        }
        deferUntilTaskEnd = true;
        buffer.append("[故障日志] 持久化失败，已转存本地日志，继续执行补偿\n");
        log.error("故障日志持久化失败，继续执行补偿。故障现场：\n{}", snapshot);
    }

    private void flush() {
        if (flusher != null && !deferUntilTaskEnd) {
            try {
                flusher.accept(buffer.toString());
            } catch (RuntimeException e) {
                log.warn("任务日志增量写入失败，终态更新时将再次写入: {}", e.getClass().getSimpleName());
            }
        }
    }

    public synchronized String content() {
        return buffer.toString();
    }
}
