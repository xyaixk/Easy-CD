package com.easy.cd.terminal;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 复用当前终端的 SSH 连接；文件数据只经过无 PTY 的容器标准流。 */
@Slf4j
final class ContainerFiles extends TerminalFiles {
    private static final String LIST =
            "cd \"$1\" && test -r . || exit 2; " +
            "for f in ./* ./.[!.]* ./..?*; do " +
            "[ -e \"$f\" ] || [ -L \"$f\" ] || continue; " +
            "info=$(stat -c '%f %s %Y' \"$f\") || exit 2; " +
            "printf '%s\\000%s\\000' \"$info\" \"${f#./}\"; done";
    private static final String STAT = "if [ -e \"$1\" ] || [ -L \"$1\" ]; then stat -c '%f %s %Y' \"$1\"; fi";
    private static final ScheduledThreadPoolExecutor TIMEOUTS = new ScheduledThreadPoolExecutor(2, runnable -> {
        Thread thread = new Thread(runnable, "container-file-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        TIMEOUTS.setRemoveOnCancelPolicy(true);
    }

    private final int idleMs;
    private volatile ChannelExec active;
    private volatile boolean closed;
    private final Session session;
    private final String id;

    ContainerFiles(Session session, String id) {
        this(session, id, 10_000);
    }

    ContainerFiles(Session session, String id, int idleMs) {
        this.idleMs = idleMs;
        if (id == null || !id.matches("[a-fA-F0-9]{6,64}")) throw new IllegalArgumentException("容器标识无效");
        this.session = session;
        this.id = id;
    }

    static String quote(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    String command(boolean input, String script, String... args) {
        StringBuilder cmd = new StringBuilder("docker exec ");
        if (input) cmd.append("-i ");
        cmd.append(id).append(" /bin/sh -c ").append(quote(script)).append(" sh");
        for (String arg : args) cmd.append(' ').append(quote(arg));
        return cmd.toString();
    }

    // 在阻塞的 SSH 读写之外计时；有进度的大文件传输不受总时长限制。
    private final class IdleTimeout {
        private final ChannelExec channel;
        private volatile long lastProgress = System.nanoTime();
        private volatile boolean expired;
        private ScheduledFuture<?> timer;
        private boolean stopped;

        IdleTimeout(ChannelExec channel) {
            this.channel = channel;
        }

        void progress() {
            lastProgress = System.nanoTime();
        }

        void check() {
            synchronized (this) {
                if (stopped) return;
                long remaining = TimeUnit.MILLISECONDS.toNanos(idleMs) - (System.nanoTime() - lastProgress);
                if (remaining > 0) {
                    timer = TIMEOUTS.schedule(this::check, remaining, TimeUnit.NANOSECONDS);
                    return;
                }
                expired = true;
            }
            channel.disconnect();
        }

        synchronized void stop() {
            stopped = true;
            if (timer != null) timer.cancel(false);
        }
    }

    private String run(InputStream upload, OutputStream download, long size, String script, String... args) throws Exception {
        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        active = channel;
        IdleTimeout timeout = new IdleTimeout(channel);
        timeout.check();
        try {
            if (closed || cancelled) throw new Failure(409, "文件操作已取消");
            channel.setCommand(command(upload != null, script, args));
            InputStream stdout = channel.getInputStream();
            OutputStream stdin = upload != null ? channel.getOutputStream() : null;
            channel.connect(Math.min(idleMs, 10_000));
            if (closed || cancelled || timeout.expired) throw new Failure(409, "文件操作已取消");
            if (stdin != null) {
                try (OutputStream out = stdin) {
                    copy(upload, out, size, timeout::progress);
                }
            }
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            if (download != null) {
                copy(stdout, download, size, timeout::progress);
            } else {
                byte[] bytes = new byte[8192];
                int count;
                while ((count = stdout.read(bytes)) != -1) {
                    if (result.size() + count > 2 * 1024 * 1024) throw new Failure(422, "目录过大，请输入子目录路径");
                    result.write(bytes, 0, count);
                    timeout.progress();
                }
            }
            while (!channel.isClosed() && !timeout.expired && !closed) Thread.sleep(10);
            timeout.stop();
            if (closed || timeout.expired) throw new Failure(409, "文件操作已取消");
            int code = channel.getExitStatus();
            if (code == 17) throw conflict();
            if (code == 18) throw metadataFailure();
            if (code != 0) throw new Failure(422, "容器文件操作失败，请检查路径、读写权限和容器工具");
            return result.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            if (timeout.expired) throw new Failure(504, "容器文件操作超时");
            throw e;
        } finally {
            timeout.stop();
            active = null;
            channel.disconnect();
        }
    }

    private String query(String script, String... args) throws Exception {
        return run(null, null, 0, script, args);
    }

    @Override String home() throws Exception {
        return query("pwd").replaceFirst("\\n$", "");
    }

    static Entry parse(String name, String fields) throws IOException {
        String[] values = fields.trim().split(" ");
        if (values.length != 3) throw new IOException("容器文件属性不完整");
        int type = Integer.parseInt(values[0], 16) & 0170000;
        return new Entry(name, type == 0040000 ? "directory" : type == 0100000 ? "file" : "other",
                Long.parseLong(values[1]), Long.parseLong(values[2]) * 1000);
    }

    @Override List<Entry> list(String dir) throws Exception {
        String[] parts = query(LIST, dir).split("\0", -1);
        if (parts.length > MAX_ENTRIES * 2 + 1) throw new Failure(422, "目录超过 5000 项，请直接输入子目录路径");
        List<Entry> result = new ArrayList<>();
        for (int i = 0; i + 1 < parts.length; i += 2) result.add(parse(parts[i + 1], parts[i]));
        return result;
    }

    @Override Entry stat(String path) throws Exception {
        String info = query(STAT, path);
        return info.isEmpty() ? null : parse(path.substring(path.lastIndexOf('/') + 1), info);
    }

    @Override void mkdir(String path) throws Exception {
        query("mkdir \"$1\"", path);
    }

    @Override void read(String path, OutputStream out, long size) throws Exception {
        run(null, out, size, "test -f \"$1\" && ! test -L \"$1\" && cat \"$1\"", path);
    }

    @Override void write(String path, InputStream in, long size) throws Exception {
        run(in, null, size, "umask 077; set -C; cat > \"$1\" && test \"$(stat -c %s \"$1\")\" = \"$2\"",
                path, Long.toString(size));
    }

    @Override void publish(String temp, String path, boolean replace) throws Exception {
        if (replace) {
            query("test -f \"$2\" && ! test -L \"$2\" && test -f \"$1\" && ! test -L \"$1\" || exit 18; " +
                    "mode=$(stat -c %a \"$2\") && owner=$(stat -c %u:%g \"$2\") || exit 18; " +
                    "case \"$mode\" in ''|*[!0-7]*|????*) exit 18;; esac; " +
                    "test \"$(stat -c %u:%g \"$1\")\" = \"$owner\" && chmod \"$mode\" \"$1\" && " +
                    "test \"$(stat -c %a:%u:%g \"$1\")\" = \"$mode:$owner\" || exit 18; " +
                    "mv -fT \"$1\" \"$2\"", temp, path);
            return;
        }
        query("ln -T \"$1\" \"$2\" || { test -e \"$2\" && exit 17; exit 2; }", temp, path);
        try {
            remove(temp);
        } catch (Exception e) {
            log.warn("容器文件已保存但临时链接清理失败: {}, cause={}", temp, e.getClass().getSimpleName());
        }
    }

    @Override void remove(String temp) throws Exception {
        query("rm -f \"$1\"", temp);
    }

    @Override public void close() {
        closed = true;
        ChannelExec channel = active;
        if (channel != null) channel.disconnect();
    }
}
