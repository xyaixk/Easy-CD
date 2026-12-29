package com.easy.cd.deploy.queue;

import com.easy.cd.auth.LoginUser;
import com.easy.cd.auth.SessionManager;
import com.easy.cd.config.WebConfig;
import com.easy.cd.config.WebSocketConfig;
import com.easy.cd.controller.DeployTaskController;
import com.easy.cd.entity.DeployTask;
import com.easy.cd.entity.Environment;
import com.easy.cd.exception.GlobalExceptionHandler;
import com.easy.cd.interceptor.AuthInterceptor;
import com.easy.cd.interceptor.LogInterceptor;
import com.easy.cd.mapper.DeployTaskMapper;
import com.easy.cd.mapper.EnvironmentMapper;
import com.easy.cd.observability.LogTailWebSocketHandler;
import com.easy.cd.terminal.HostTerminalWebSocketHandler;
import com.easy.cd.terminal.TerminalWebSocketHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = TaskLogIntegrationTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.servlet.context-path=/api"})
class TaskLogIntegrationTest {

    @Configuration
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @EnableScheduling
    @Import({WebConfig.class, WebSocketConfig.class, AuthInterceptor.class, LogInterceptor.class,
            SessionManager.class, TaskLogWebSocketHandler.class, TaskLogAccess.class,
            DeployTaskController.class, GlobalExceptionHandler.class})
    static class Config { }

    @MockBean private TerminalWebSocketHandler terminal;
    @MockBean private HostTerminalWebSocketHandler hostTerminal;
    @MockBean private LogTailWebSocketHandler loki;
    @MockBean private DeployTaskMapper tasks;
    @MockBean private EnvironmentMapper environments;
    @MockBean private DeployTaskQueueService queue;
    @Autowired private SessionManager sessions;
    @Autowired private ObjectMapper json;
    @Autowired private TestRestTemplate http;
    @LocalServerPort private int port;

    private final List<WebSocketSession> clients = new ArrayList<>();
    private final TaskLogContext context = new TaskLogContext(s -> { });
    private final Environment environment = new Environment();
    private String token;

    @BeforeEach
    void prepare() {
        TaskLogContext.bind(context);
        DeployTask task = new DeployTask();
        task.setId(41L);
        task.setEnvironmentId(8L);
        task.setCommandLog("old");
        task.setStatus("RUNNING");
        environment.setNeedLogin(true);
        when(tasks.selectById(41L)).thenReturn(task);
        when(tasks.selectEnvironmentId(41L)).thenReturn(8L);
        when(environments.selectById(8L)).thenReturn(environment);
        when(queue.runningLog(41L)).thenReturn(context);
        token = sessions.createSession(LoginUser.builder().username("tester").build());
    }

    @AfterEach
    void cleanup() throws Exception {
        TaskLogContext.unbind();
        sessions.remove(token);
        for (WebSocketSession client : clients) client.close();
    }

    @Test
    void protectedSnapshotThenLiveUpdatesWithTwoIndependentSubscribers() throws Exception {
        TaskLogContext.stream("历史");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        JsonNode detail = http.exchange(url("/task/41"), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class)
                .getBody().path("data");
        assertEquals("历史\n", detail.path("commandLog").asText());
        assertEquals(0, detail.path("logRevision").asInt(-1));
        TaskLogContext.stream("进度 --password passwordValue");
        Subscriber a = subscribe(token, 3);
        Subscriber b = subscribe(token, 0);
        assertEquals("进度 --password ***\n", a.read().path("text").asText());
        assertEquals(context.content(), b.read().path("text").asText());
        clients.get(0).close();
        TaskLogContext.stream("完成");
        assertEquals("完成\n", b.read().path("text").asText());
        when(queue.runningLog(41L)).thenReturn(null);
        assertEquals("sync", b.read().path("type").asText());
    }

    @Test
    void privateEnvironmentRejectsAnonymousHttpAndWebSocketAndRevokedSessions() throws Exception {
        TaskLogContext.stream("private text");
        for (String path : new String[]{"/task/list?environmentId=8", "/task/41"}) {
            JsonNode body = http.getForObject(url(path), JsonNode.class);
            assertNotEquals(200, body.path("code").asInt());
            assertFalse(body.toString().contains("private text"));
        }
        Subscriber denied = subscribe("", 0);
        denied.assertDenied();
        Subscriber active = subscribe(token, 0);
        assertEquals(context.content(), active.read().path("text").asText());
        sessions.remove(token);
        TaskLogContext.stream("after logout");
        active.assertDenied();
    }

    @Test
    void largeHistoryArrivesAsContiguousBoundedFrames() throws Exception {
        environment.setNeedLogin(false);
        String line = String.join("", Collections.nCopies(12000, "中"));
        for (int i = 0; i < 6; i++) TaskLogContext.stream(line);
        Subscriber receiver = subscribe("", 0);
        StringBuilder history = new StringBuilder();
        JsonNode slice;
        do {
            slice = receiver.read();
            assertEquals(history.length(), slice.get("offset").asInt());
            String text = slice.get("text").asText();
            assertTrue(text.length() <= 32 * 1024 && !text.isEmpty());
            history.append(text);
        } while (slice.path("more").asBoolean());
        assertEquals(context.content(), history.toString());
    }

    @Test
    void publicEnvironmentAllowsAnonymousAndReplaysInvalidCursor() throws Exception {
        environment.setNeedLogin(false);
        TaskLogContext.stream("public");
        JsonNode slice = subscribe("", 100).read();
        assertTrue(slice.path("reset").asBoolean());
        assertEquals(0, slice.path("offset").asInt());
        assertEquals(context.content(), slice.path("text").asText());
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + "/api" + path;
    }

    private Subscriber subscribe(String credential, int offset) throws Exception {
        Subscriber receiver = new Subscriber();
        WebSocketSession ws = new StandardWebSocketClient().doHandshake(receiver,
                url("/task/logs/live").replace("http:", "ws:")).get(5, TimeUnit.SECONDS);
        clients.add(ws);
        ws.setTextMessageSizeLimit(256 * 1024);
        ws.sendMessage(new TextMessage("{\"taskId\":41,\"environmentId\":999,\"revision\":0,\"offset\":"
                + offset + ",\"token\":\"" + credential + "\"}"));
        return receiver;
    }

    private class Subscriber extends TextWebSocketHandler {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();

        @Override
        public void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.add(status);
        }

        JsonNode read() throws Exception {
            String message = messages.poll(5, TimeUnit.SECONDS);
            assertNotNull(message, "未收到日志帧，连接状态：" + closed);
            return json.readTree(message);
        }

        void assertDenied() throws Exception {
            CloseStatus status = closed.poll(5, TimeUnit.SECONDS);
            assertNotNull(status);
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), status.getCode());
            assertTrue(messages.isEmpty());
        }
    }
}
