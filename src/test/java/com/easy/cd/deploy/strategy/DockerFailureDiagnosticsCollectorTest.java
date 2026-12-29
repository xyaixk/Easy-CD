package com.easy.cd.deploy.strategy;

import com.easy.cd.deploy.queue.TaskLogContext;
import com.easy.cd.util.SshExecutor;
import com.easy.cd.util.SshExecutor.SshResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DockerFailureDiagnosticsCollectorTest {

    private final SshExecutor ssh = mock(SshExecutor.class);
    private final DockerFailureDiagnosticsCollector collector = new DockerFailureDiagnosticsCollector(ssh);
    private final TaskLogContext context = new TaskLogContext(content -> { });

    @BeforeEach
    void bind() {
        TaskLogContext.bind(context);
    }

    @AfterEach
    void unbind() {
        TaskLogContext.unbind();
    }

    @Test
    void filtersBaselineAndMasksCredentialsOnBothStreams() {
        when(ssh.executeCommandWithFailoverQuiet(anyList(), startsWith("docker service ps "), eq(10000), eq(400_000), any()))
                .thenAnswer(taskLines("{\"ID\":\"old\",\"Node\":\"old-node\"}\n"
                        + "{\"ID\":\"new\",\"Node\":\"worker\",\"CurrentState\":\"Rejected\","
                        + "\"Error\":\"DB_PASSWORD=abc123\"}"));
        when(ssh.executeCommandWithFailoverQuiet(anyList(), contains("--tail 200"), eq(15000), eq(400_000)))
                .thenReturn(new SshResult(0, "api.1.old@node | stale\napi.1.new@node | Authorization: Bearer abc123\n"
                        + "{\"token\":\"abc123\"}", "Connection refused http://me:abc123@db"));
        String snapshot = collect();
        assertTrue(snapshot.contains("worker"));
        assertTrue(snapshot.contains("Rejected"));
        assertTrue(snapshot.contains("api.1.new"));
        assertTrue(snapshot.contains("Connection refused"));
        assertFalse(snapshot.contains("old-node"));
        assertFalse(snapshot.contains("stale"));
        assertFalse(snapshot.contains("abc123"));
    }

    @Test
    void preservesReasonAndStillCollectsWhenTaskQueryThrowsAndDriverFails() {
        when(ssh.executeCommandWithFailoverQuiet(anyList(), startsWith("docker service ps "), anyInt(), anyInt(), any()))
                .thenThrow(new IllegalStateException("manager unavailable"));
        when(ssh.executeCommandWithFailoverQuiet(anyList(), startsWith("docker service logs "), anyInt(), anyInt()))
                .thenReturn(new SshResult(1, "", "not supported by logging driver"));
        String snapshot = collect();
        assertTrue(snapshot.contains("未收敛"));
        assertTrue(snapshot.contains("manager unavailable"));
        assertTrue(snapshot.contains("not supported by logging driver"));
    }

    @Test
    void reportsTimeoutAndEmptyLogs() {
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), anyInt()))
                .thenReturn(new SshResult(0, "", ""));
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), anyInt(), any()))
                .thenReturn(SshResult.timeout("task timeout"));
        String snapshot = collect();
        assertTrue(snapshot.contains("task timeout"));
        assertTrue(snapshot.contains("暂无应用日志"));
    }

    @Test
    void keepsLatestStackTraceBeyondStandardBlockAndTotalLimit() {
        String block = String.join("", Collections.nCopies(20000, "x"));
        for (int i = 0; i < 51; i++) {
            TaskLogContext.append(block);
        }
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), anyInt()))
                .thenReturn(new SshResult(0, "discard-me" + String.join("", Collections.nCopies(6, block)) + "root cause", ""));
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), anyInt(), any()))
                .thenAnswer(taskLines("{\"ID\":\"new\",\"Node\":\"worker\"}"));
        collect();
        TaskLogContext.append("[任务失败] 删除失败服务未完成");
        String snapshot = context.content();
        assertTrue(snapshot.contains("worker"));
        assertTrue(snapshot.contains("截断"));
        assertTrue(snapshot.contains("root cause"));
        assertTrue(snapshot.contains("删除失败服务未完成"));
        assertFalse(snapshot.contains("discard-me"));
        assertTrue(snapshot.length() <= 1_000_000);
    }

    @Test
    void marksTruncationAndIgnoresMalformedTaskRowsWithoutEchoingFragments() {
        ReflectionTestUtils.setField(collector, "maxLogLength", 1024);
        SshResult tasks = new SshResult(0, "orphaned-secret\"}\n{\"ID\":\"new\",\"Node\":\"worker\"}", "");
        SshResult logs = new SshResult(0, "", "");
        ReflectionTestUtils.setField(logs, "outputTruncated", true);
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), eq(4096)))
                .thenReturn(logs);
        when(ssh.executeCommandWithFailoverQuiet(anyList(), anyString(), anyInt(), eq(4096), any()))
                .thenAnswer(taskLines(tasks.getStdout()));
        String snapshot = collect();
        assertTrue(snapshot.contains("worker"));
        assertTrue(snapshot.contains("截断"));
        assertFalse(snapshot.contains("orphaned-secret"));
        assertFalse(snapshot.contains("暂无应用日志"));
    }

    @Test
    void disabledSkipsBothCommands() {
        ReflectionTestUtils.setField(collector, "enabled", false);
        assertEquals("", collect());
        verifyNoInteractions(ssh);
    }

    private org.mockito.stubbing.Answer<SshResult> taskLines(String output) {
        return call -> {
            Consumer<String> listener = call.getArgument(4);
            for (String line : output.split("\n")) listener.accept(line);
            return new SshResult(0, "", "");
        };
    }

    private String collect() {
        collector.collect(Collections.emptyList(), "api", "app:v2", Collections.singleton("old"), "未收敛");
        return context.content();
    }
}
