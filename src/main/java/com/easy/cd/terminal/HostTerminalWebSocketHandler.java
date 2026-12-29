package com.easy.cd.terminal;

import com.easy.cd.auth.LoginUser;
import com.easy.cd.auth.SessionManager;
import com.easy.cd.entity.Environment;
import com.easy.cd.mapper.EnvironmentMapper;
import com.easy.cd.monitor.entity.HostInfo;
import com.easy.cd.monitor.mapper.HostInfoMapper;
import com.easy.cd.util.SshExecutor;
import com.easy.cd.util.SshExecutor.SshHost;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSchException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import javax.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** 首帧仅接收 hostId 和登录 token；SSH 就绪后沿用容器终端的输入、尺寸和二进制输出协议。 */
@Component
@Slf4j
@RequiredArgsConstructor
public class HostTerminalWebSocketHandler extends TextWebSocketHandler {
    private static final long AUTH_TIMEOUT = TimeUnit.SECONDS.toNanos(10);
    private static final long IDLE_TIMEOUT = TimeUnit.MINUTES.toNanos(30);
    private static final CloseStatus LOGIN_REQUIRED = CloseStatus.POLICY_VIOLATION.withReason("请先登录或重新登录");
    private static final CloseStatus AUTH_EXPIRED = CloseStatus.BAD_DATA.withReason("SSH 认证等待超时，请重新连接");
    private static final CloseStatus UNAVAILABLE = CloseStatus.SERVER_ERROR.withReason("宿主机 SSH 连接失败，请检查节点和 SSH 配置");

    private final SessionManager sessions;
    private final HostInfoMapper hosts;
    private final EnvironmentMapper environments;
    private final TerminalTargetHostResolver resolver;
    private final SshExecutor ssh;
    private final ObjectMapper json;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();

    private static final class Client {
        final WebSocketSession socket;
        volatile LoginUser user;
        volatile long lastInput = System.nanoTime();
        volatile long hostId;
        volatile ChannelShell shell;
        volatile TerminalFileSession files;
        OutputStream stdin;

        Client(WebSocketSession socket) {
            this.socket = socket;
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        socket.setTextMessageSizeLimit(64 * 1024);
        clients.put(socket.getId(), new Client(socket));
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        Client client = clients.get(socket.getId());
        if (client == null) return;
        String frame = message.getPayload();
        try {
            if (client.user == null) {
                authenticate(client, frame);
            } else if (!authorized(client)) {
                close(client, LOGIN_REQUIRED);
            } else if (frame.startsWith("0") && frame.length() > 1) {
                client.lastInput = System.nanoTime();
                client.stdin.write(frame.substring(1).getBytes(StandardCharsets.UTF_8));
                client.stdin.flush();
            } else if (frame.startsWith("1") && frame.length() <= 128) {
                JsonNode size = json.readTree(frame.substring(1));
                int cols = size.path("cols").asInt();
                int rows = size.path("rows").asInt();
                if (cols > 0 && cols <= 4096 && rows > 0 && rows <= 4096) {
                    client.shell.setPtySize(cols, rows, cols * 8, rows * 16);
                }
            } else {
                close(client, CloseStatus.BAD_DATA);
            }
        } catch (JsonProcessingException e) {
            close(client, CloseStatus.BAD_DATA);
        } catch (Exception e) {
            log.warn("宿主机 SSH 异常: hostId={}, cause={}", client.hostId, e.getClass().getSimpleName());
            close(client, UNAVAILABLE);
        }
    }

    private void authenticate(Client client, String frame) throws Exception {
        if (frame.length() > 1024) {
            close(client, CloseStatus.BAD_DATA);
            return;
        }
        if (System.nanoTime() - client.lastInput >= AUTH_TIMEOUT) {
            close(client, AUTH_EXPIRED);
            return;
        }
        JsonNode request = json.readTree(frame);
        LoginUser user = sessions.getByToken(request.path("token").asText(""));
        if (user == null) {
            close(client, LOGIN_REQUIRED);
            return;
        }
        client.user = user;
        client.hostId = request.path("hostId").asLong();
        HostInfo host = client.hostId > 0 ? hosts.selectById(client.hostId) : null;
        if (host == null || host.getEnvironmentId() == null) {
            close(client, CloseStatus.BAD_DATA.withReason("宿主机不存在"));
            return;
        }
        Environment env = environments.selectById(host.getEnvironmentId());
        SshHost target = resolver.resolveHost(env, host);
        if (target == null) {
            close(client, CloseStatus.BAD_DATA.withReason("节点已变更或缺少 SSH 配置，请刷新后重试"));
            return;
        }
        if (!authorized(client)) {
            close(client, LOGIN_REQUIRED);
            return;
        }

        ChannelShell shell = ssh.newShellChannel(target);
        try {
            shell.setPty(true);
            shell.setPtyType("xterm-256color");
            InputStream output = shell.getInputStream();
            client.stdin = shell.getOutputStream();
            shell.connect(10_000);
            // 建连期间浏览器可能关闭或用户已退出，未交给会话管理的通道由 finally 回收。
            synchronized (client) {
                if (!authorized(client)) {
                    close(client, LOGIN_REQUIRED);
                    return;
                }
                client.shell = shell;
                client.socket.sendMessage(new TextMessage("ready"));
                if (request.path("files").asBoolean(false)) {
                    client.files = new TerminalFileSession(shell.getSession(), null, "host:" + client.hostId);
                    client.socket.sendMessage(new TextMessage("files:" + client.files.key));
                }
                log.info("宿主机 SSH 已连接: userId={}, hostId={}, environmentId={}, session={}",
                        user.getUserId(), client.hostId, env.getId(), client.socket.getId());
                Thread pump = new Thread(() -> forwardOutput(client, output), "host-ssh-" + client.socket.getId());
                pump.setDaemon(true);
                pump.start();
            }
        } finally {
            if (client.shell == null) disconnectShell(shell);
        }
    }

    TerminalFileSession files(String key, LoginUser user) {
        for (Client client : clients.values()) {
            TerminalFileSession files = client.files;
            if (files != null && files.key.equals(key) && client.user == user && authorized(client)) {
                client.lastInput = System.nanoTime();
                return files;
            }
        }
        return null;
    }

    private boolean authorized(Client client) {
        return clients.get(client.socket.getId()) == client && client.socket.isOpen()
                && sessions.getByToken(client.user.getToken()) == client.user;
    }

    private void forwardOutput(Client client, InputStream output) {
        CloseStatus status = CloseStatus.NORMAL;
        try {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = output.read(buffer)) != -1) {
                if (!authorized(client)) {
                    status = LOGIN_REQUIRED;
                    break;
                }
                client.socket.sendMessage(new BinaryMessage(Arrays.copyOf(buffer, count)));
            }
        } catch (IOException | RuntimeException e) {
            status = UNAVAILABLE;
            log.debug("宿主机 SSH 输出结束: hostId={}, cause={}", client.hostId, e.getClass().getSimpleName());
        } finally {
            close(client, status);
        }
    }

    @Scheduled(fixedDelay = 2000)
    public void expireSessions() {
        expireSessions(System.nanoTime());
    }

    void expireSessions(long now) {
        for (Client client : clients.values()) {
            if (client.user == null) {
                if (now - client.lastInput >= AUTH_TIMEOUT) close(client, AUTH_EXPIRED);
            } else if (!authorized(client)) {
                close(client, LOGIN_REQUIRED);
            } else if (now - client.lastInput >= IDLE_TIMEOUT) {
                close(client, CloseStatus.NORMAL.withReason("30 分钟无输入，SSH 会话已关闭"));
            }
        }
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable exception) {
        close(clients.get(socket.getId()), CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        close(clients.get(socket.getId()), status);
    }

    private void close(Client client, CloseStatus status) {
        if (client == null) return;
        WebSocketSession socket = client.socket;
        synchronized (client) {
            if (!clients.remove(socket.getId(), client)) return;
        }
        if (client.files != null) client.files.shutdown();
        if (client.shell != null) disconnectShell(client.shell);
        log.info("宿主机 SSH 已关闭: userId={}, hostId={}, session={}, code={}",
                client.user == null ? null : client.user.getUserId(), client.hostId, socket.getId(), status.getCode());
        try {
            if (socket.isOpen()) socket.close(status);
        } catch (IOException e) {
            log.debug("宿主机 WebSocket 关闭失败: session={}", socket.getId(), e);
        }
    }

    private void disconnectShell(ChannelShell shell) {
        try {
            shell.disconnect();
        } finally {
            try {
                shell.getSession().disconnect();
            } catch (JSchException e) {
                log.warn("宿主机 SSH 通道缺少关联会话", e);
            }
        }
    }

    @PreDestroy
    public void destroy() {
        clients.values().forEach(client -> close(client, CloseStatus.GOING_AWAY));
    }
}
