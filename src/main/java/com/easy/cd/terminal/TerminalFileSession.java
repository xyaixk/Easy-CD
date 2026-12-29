package com.easy.cd.terminal;

import com.jcraft.jsch.Session;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 只由已打开的交互终端签发，目标不从 HTTP 请求中读取。 */
@Slf4j
@RequiredArgsConstructor
final class TerminalFileSession {
    final String key = UUID.randomUUID().toString();
    final Session ssh;
    final String containerId;
    final String auditTarget;

    private final Map<UUID, TerminalFiles> uploads = new HashMap<>();
    private final Set<CompletableFuture<Void>> cleanups = new HashSet<>();
    private volatile boolean closed;

    TerminalFiles open() throws Exception {
        if (closed || !ssh.isConnected()) throw new TerminalFiles.Failure(410, "终端已断开，请重新连接");
        return openChannel();
    }

    private TerminalFiles openChannel() throws Exception {
        return containerId == null ? new SftpFiles(ssh) : new ContainerFiles(ssh, containerId);
    }

    synchronized void register(UUID id, TerminalFiles files) {
        if (closed) throw new TerminalFiles.Failure(410, "终端已关闭");
        if (uploads.putIfAbsent(id, files) != null) throw new TerminalFiles.Failure(409, "上传任务重复");
    }

    synchronized void finish(UUID id, TerminalFiles files) {
        uploads.remove(id, files);
    }

    synchronized void cancel(UUID id) {
        TerminalFiles files = uploads.get(id);
        if (files == null || files.cancelled) return;
        files.cancelled = true;
        CompletableFuture<Void> cleanup = CompletableFuture.runAsync(() -> {
            try {
                files.close();
            } catch (RuntimeException e) {
                log.warn("取消上传通道失败: {}, cause={}", auditTarget, e.getClass().getSimpleName());
            }
            try {
                String temp = files.temporary;
                if (temp == null) return;
                try (TerminalFiles cleaner = openChannel()) {
                    cleaner.remove(temp);
                }
            } catch (Exception e) {
                log.warn("取消上传后清理临时文件失败: {}, cause={}", files.temporary, e.getClass().getSimpleName());
            }
        });
        cleanups.add(cleanup);
        cleanup.whenComplete((ignored, error) -> {
            synchronized (this) {
                cleanups.remove(cleanup);
            }
        });
    }

    // 关闭终端时不再接收新上传；等待期间保留 SSH 连接供独立清理通道使用。
    void shutdown() {
        CompletableFuture<Void> pending;
        synchronized (this) {
            closed = true;
            uploads.keySet().forEach(this::cancel);
            pending = CompletableFuture.allOf(cleanups.toArray(new CompletableFuture<?>[0]));
        }
        try {
            pending.get(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("终端文件清理被中断: {}", auditTarget);
        } catch (ExecutionException | TimeoutException e) {
            log.warn("终端文件清理未完成: {}, cause={}", auditTarget, e.getClass().getSimpleName());
        }
    }
}
