package com.easy.cd.util;

import com.easy.cd.deploy.queue.TaskLogContext;
import com.easy.cd.deploy.strategy.DockerFailureDiagnosticsCollector;
import com.easy.cd.util.SshExecutor.SshHost;
import com.easy.cd.util.SshExecutor.SshResult;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SshTaskLogTest {
    private final SshExecutor executor = new SshExecutor();
    private final TaskLogContext log = new TaskLogContext(content -> fail("SSH 读线程不应同步写库"));
    private final ChannelExec channel = mock(ChannelExec.class);
    private final Session session = mock(Session.class);
    private final List<SshHost> hosts = Arrays.asList(
            new SshHost("one", 22, "user", null, null),
            new SshHost("two", 22, "user", null, null));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void prepare() throws Exception {
        TaskLogContext.bind(log);
        Map<String, Session> pool = (Map<String, Session>) ReflectionTestUtils.getField(executor, "sessionPool");
        for (SshHost host : hosts) pool.put(host.getKey(), session);
        when(session.isConnected()).thenReturn(true);
        when(session.openChannel("exec")).thenReturn(channel);
        when(channel.getInputStream()).thenReturn(bytes("中文进度\r下载完成\n"));
        when(channel.getExtInputStream()).thenReturn(bytes("error --token private\n"));
    }

    @AfterEach
    void cleanup() {
        TaskLogContext.unbind();
    }

    @Test
    void exposesOutputBeforeExitKeepsResultAndDoesNotReplayOrAppendTwice() throws Exception {
        when(channel.isClosed()).thenAnswer(call -> {
            assertTrue(log.content().contains("中文进度\n下载完成\n"));
            assertTrue(log.content().contains("error --token ***"));
            assertFalse(log.content().contains("[exit"));
            return true;
        });
        when(channel.getExitStatus()).thenReturn(2);
        SshResult result = executor.executeCommandWithFailover(hosts, "docker pull registry/app", 500);
        verify(session, times(1)).openChannel("exec");
        assertEquals(2, result.getExitCode());
        assertEquals("中文进度\r下载完成\n", result.getStdout());
        assertEquals("error --token private\n", result.getStderr());
        assertFalse(log.content().contains("private"));
        assertEquals(log.content().indexOf("中文进度"), log.content().lastIndexOf("中文进度"));
        assertTrue(log.content().endsWith("[exit 2]\n"));
    }

    @Test
    void quietCommandsNeverLeakIntoLiveLog() {
        when(channel.isClosed()).thenReturn(true);
        when(channel.getExitStatus()).thenReturn(0);
        assertTrue(executor.executeCommandWithFailoverQuiet(hosts, "docker service ps app", 500, 2048).isSuccess());
        assertEquals("", log.content());
    }

    @Test
    void inspectReturnsStructuredSecretsOnlyToCaller() throws Exception {
        String json = "{\"Args\":[\"--password\",\"demo-value\"]}";
        when(channel.getInputStream()).thenReturn(bytes(json));
        when(channel.isClosed()).thenReturn(true);
        SshResult result = executor.executeCommandWithFailover(hosts, "docker service inspect app --format '{{json .}}'");
        assertEquals(json, result.getStdout());
        assertEquals("", log.content());
    }

    @Test
    void diagnosticTasksSurviveHistoryLongerThanTheSshBufferOnBothSides() throws Exception {
        String history = String.join("", Collections.nCopies(500, "{\"ID\":\"old\",\"Node\":\"old-node\"}\n"));
        String failure = "{\"ID\":\"new\",\"Node\":\"worker-01\",\"Error\":\"pull failed\"}\n";
        when(channel.getInputStream()).thenReturn(bytes(history + failure + history), bytes(""));
        when(channel.getExtInputStream()).thenReturn(bytes(""));
        when(channel.isClosed()).thenReturn(true);
        DockerFailureDiagnosticsCollector collector = new DockerFailureDiagnosticsCollector(executor);
        ReflectionTestUtils.setField(collector, "maxLogLength", 1024);
        TaskLogContext context = new TaskLogContext(ignored -> { });
        TaskLogContext.bind(context);
        collector.collect(hosts, "api", "app:v2", Collections.singleton("old"), "failed");
        assertTrue(context.content().contains("worker-01"));
        assertTrue(context.content().contains("pull failed"));
        assertFalse(context.content().contains("old-node"));
    }

    @Test
    void timeoutAfterStartingNeverAttemptsAnotherManager() throws Exception {
        when(channel.isClosed()).thenReturn(false);
        SshResult result = executor.executeCommandWithFailover(hosts, "docker service update --force app", 5);
        assertTrue(result.isTimeout());
        assertTrue(log.content().contains("超时"));
        assertTrue(log.content().contains("中文进度"));
        verify(session, times(1)).openChannel("exec");
    }

    private ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
