package com.easy.cd.deploy.queue;

import com.easy.cd.auth.SessionManager;
import com.easy.cd.exception.BusinessException;
import com.easy.cd.mapper.DeployTaskMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.standard.StandardWebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import javax.annotation.PreDestroy;
import javax.websocket.Session;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 每个连接只保留游标，发送端从同一份已脱敏任务日志读取，绝不在部署线程发送。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskLogWebSocketHandler extends TextWebSocketHandler {
    // 即使所有字符都被 JSON 转义为 6 个字节，单帧仍小于 256 KiB。
    private static final int CHUNK_CHARS = 32 * 1024;
    private static final long HEARTBEAT = TimeUnit.SECONDS.toNanos(20);
    private static final long SUBSCRIBE_TIMEOUT = TimeUnit.SECONDS.toNanos(10);

    private final DeployTaskQueueService queue;
    private final DeployTaskMapper tasks;
    private final TaskLogAccess access;
    private final SessionManager sessions;
    private final ObjectMapper json;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor senders = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), r -> {
                Thread thread = new Thread(r, "task-log-ws");
                thread.setDaemon(true);
                return thread;
            });

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(1024);
        if (session instanceof StandardWebSocketSession) {
            Session nativeSession = ((StandardWebSocketSession) session).getNativeSession();
            nativeSession.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", 5_000L);
        }
        clients.put(session.getId(), new Client(session));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage frame) {
        Client client = clients.get(session.getId());
        if (client == null) return;
        if (client.taskId != null || frame.getPayloadLength() > 1024) {
            close(client, CloseStatus.BAD_DATA);
            return;
        }
        try {
            // 凭据只出现在首帧，不出现在 URL 和访问日志中。环境必须从任务记录获取。
            JsonNode request = json.readTree(frame.getPayload());
            long taskId = request.path("taskId").asLong(0);
            client.environmentId = taskId > 0 ? tasks.selectEnvironmentId(taskId) : null;
            if (client.environmentId == null) {
                close(client, CloseStatus.POLICY_VIOLATION);
                return;
            }
            client.token = request.path("token").asText("");
            client.loginRequired = access.requiresLogin(client.environmentId);
            if (!authorized(client)) {
                close(client, CloseStatus.POLICY_VIOLATION);
                return;
            }
            client.offset = request.path("offset").asInt(0);
            client.revision = request.path("revision").asInt(-1);
            client.taskId = taskId;
        } catch (JsonProcessingException e) {
            close(client, CloseStatus.BAD_DATA);
        } catch (BusinessException e) {
            close(client, CloseStatus.POLICY_VIOLATION);
        } catch (RuntimeException e) {
            log.warn("订阅部署日志失败: {}", e.getClass().getSimpleName());
            close(client, CloseStatus.SERVER_ERROR);
        }
    }

    private boolean authorized(Client client) {
        return !client.loginRequired || sessions.getByToken(client.token) != null;
    }

    @Scheduled(fixedDelay = 200)
    public void dispatch() {
        for (Client client : clients.values()) {
            if (!client.busy.compareAndSet(false, true)) continue;
            try {
                senders.execute(() -> {
                    try {
                        sendNext(client);
                    } catch (IOException | RuntimeException e) {
                        log.debug("任务日志推送中断: taskId={}, cause={}", client.taskId, e.getClass().getSimpleName());
                        close(client, CloseStatus.SERVER_ERROR);
                    } finally {
                        client.busy.set(false);
                    }
                });
            } catch (RejectedExecutionException e) {
                // 不排队缓存日志，下一轮仍从上次成功发送的偏移读取。
                client.busy.set(false);
            }
        }
    }

    private void sendNext(Client client) throws IOException {
        WebSocketSession session = client.session;
        if (!session.isOpen()) {
            clients.remove(session.getId());
            return;
        }
        long now = System.nanoTime();
        Long taskId = client.taskId;
        if (taskId == null) {
            if (now - client.connectedAt > SUBSCRIBE_TIMEOUT) close(client, CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (now - client.authCheckedAt >= HEARTBEAT) {
            client.loginRequired = access.requiresLogin(client.environmentId);
            client.authCheckedAt = now;
        }
        if (!authorized(client)) {
            close(client, CloseStatus.POLICY_VIOLATION);
            return;
        }
        TaskLogContext context = queue.runningLog(taskId);
        if (context == null) {
            // 任务已结束或在其他实例执行，由客户端回查 HTTP 详情。
            session.sendMessage(new TextMessage("{\"type\":\"sync\"}"));
            close(client, CloseStatus.NORMAL);
            return;
        }
        TaskLogContext.Slice slice = context.slice(client.revision, client.offset, CHUNK_CHARS);
        if (client.ready && !slice.isReset() && slice.getText().isEmpty()) {
            if (now - client.sentAt < HEARTBEAT) return;
            session.sendMessage(new TextMessage("{\"type\":\"heartbeat\"}"));
        } else {
            session.sendMessage(new TextMessage(json.writeValueAsString(slice)));
            client.offset = slice.getOffset() + slice.getText().length();
            client.revision = slice.getRevision();
            client.ready = true;
        }
        client.sentAt = now;
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        Client client = clients.get(session.getId());
        if (client != null) close(client, CloseStatus.SERVER_ERROR);
    }

    private void close(Client client, CloseStatus status) {
        if (!clients.remove(client.session.getId(), client)) return;
        try {
            client.session.close(status);
        } catch (IOException | RuntimeException e) {
            log.debug("任务日志连接关闭异常: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    public void shutdown() {
        senders.shutdownNow();
        clients.values().forEach(client -> close(client, CloseStatus.GOING_AWAY));
    }

    @RequiredArgsConstructor
    private static final class Client {
        private final WebSocketSession session;
        private final AtomicBoolean busy = new AtomicBoolean();
        private final long connectedAt = System.nanoTime();
        private long authCheckedAt = connectedAt;
        private long sentAt;
        private boolean ready;
        private boolean loginRequired;
        private String token;
        private Long environmentId;
        private int revision;
        private int offset;
        private volatile Long taskId;
    }
}
