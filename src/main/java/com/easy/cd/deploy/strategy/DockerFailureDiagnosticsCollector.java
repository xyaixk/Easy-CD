package com.easy.cd.deploy.strategy;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.easy.cd.deploy.queue.DeployLogSanitizer;
import com.easy.cd.deploy.queue.TaskLogContext;
import com.easy.cd.util.SshExecutor;
import com.easy.cd.util.SshExecutor.SshHost;
import com.easy.cd.util.SshExecutor.SshResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class DockerFailureDiagnosticsCollector {

    private static final String TRUNCATED = "...[输出过长已截断]...\n";
    private static final String[] TASK_FIELDS = {"ID", "Name", "Node", "Image", "DesiredState", "CurrentState", "Error"};
    private final SshExecutor sshExecutor;

    @Value("${deploy.diagnostics.enabled:true}")
    private boolean enabled = true;

    @Value("${deploy.diagnostics.task-timeout-ms:10000}")
    private int taskTimeoutMs = 10_000;

    @Value("${deploy.diagnostics.log-timeout-ms:15000}")
    private int logTimeoutMs = 15_000;

    @Value("${deploy.diagnostics.log-tail:200}")
    private int logTail = 200;

    @Value("${deploy.diagnostics.max-log-length:100000}")
    private int maxLogLength = 100_000;

    public void collect(List<SshHost> hosts, String service, String image,
                        Set<String> baselineTaskIds, String reason) {
        if (!enabled) {
            return;
        }
        try {
            if (!service.matches("[a-zA-Z0-9][a-zA-Z0-9._-]*")) {
                throw new IllegalArgumentException("服务名不合法");
            }
            int limit = Math.max(1024, Math.min(maxLogLength, 800_000));
            String header = "========== 部署故障现场 ==========\n服务名称: " + service
                    + "\n部署镜像: " + image + "\n失败原因: " + reason + "\n";
            // UTF-8 每字符最多 4 字节，不能等 SSH 完整返回后才限制输出。
            int maxOutputBytes = limit * 4;
            String tasks = collectTasks(hosts, service, baselineTaskIds, maxOutputBytes);
            String logs = collectLogs(hosts, service, baselineTaskIds, maxOutputBytes);
            String prefix = StringUtils.abbreviate(DeployLogSanitizer.mask(header), limit / 4)
                    + "\n========== Task 状态及节点 ==========\n"
                    + StringUtils.abbreviate(DeployLogSanitizer.mask(tasks), TRUNCATED, limit / 3)
                    + "\n========== Service 应用日志 ==========\n";
            String footer = "\n========== 故障采集结束 ==========\n";
            int remaining = limit - prefix.length() - footer.length();
            String masked = DeployLogSanitizer.mask(logs);
            String tail = masked.length() <= remaining ? masked
                    : TRUNCATED + StringUtils.right(masked, remaining - TRUNCATED.length());
            TaskLogContext.saveDiagnostics(prefix + tail + footer);
        } catch (RuntimeException e) {
            // 诊断本身不得改变原始部署结果或阻止清理。
            log.error("故障现场采集异常，继续执行补偿: {}", e.getClass().getSimpleName());
            TaskLogContext.append("[故障日志] 采集异常，继续执行补偿");
        }
    }

    private String collectTasks(List<SshHost> hosts, String service, Set<String> baseline, int maxOutputBytes) {
        StringBuilder tasks = new StringBuilder();
        try {
            SshResult result = sshExecutor.executeCommandWithFailoverQuiet(hosts,
                    "docker service ps " + service + " --no-trunc --format '{{json .}}'", taskTimeoutMs,
                    maxOutputBytes, line -> {
                        if (tasks.length() < maxOutputBytes / 4) appendNewTask(tasks, baseline, line);
                    });
            if (!result.isSuccess()) {
                tasks.append("Task 查询失败: ").append(result.getStderr()).append('\n');
            }
            return tasks.length() == 0 ? "暂无本次部署的 Task 信息" : tasks.toString();
        } catch (RuntimeException e) {
            return "Task 查询异常: " + e.getMessage();
        }
    }

    private void appendNewTask(StringBuilder tasks, Set<String> baseline, String line) {
        if (line.trim().isEmpty()) return;
        try {
            JSONObject task = JSON.parseObject(line);
            if (task == null || StringUtils.isBlank(task.getString("ID"))) {
                tasks.append("已忽略无 ID 的 Task 行\n");
                return;
            }
            if (baseline.contains(task.getString("ID"))) return;
            for (String key : TASK_FIELDS) {
                tasks.append(key).append(": ").append(StringUtils.defaultIfBlank(task.getString(key), "-"))
                        .append('\n');
            }
            tasks.append('\n');
        } catch (RuntimeException e) {
            tasks.append("已忽略无法解析的 Task 行\n");
        }
    }

    private String collectLogs(List<SshHost> hosts, String service, Set<String> baseline, int maxOutputBytes) {
        try {
            int tail = Math.max(1, Math.min(logTail, 1000));
            String command = "docker service logs --timestamps --no-trunc --no-color --tail " + tail
                    + " " + service + " 2>&1";
            SshResult result = sshExecutor.executeCommandWithFailoverQuiet(hosts, command, logTimeoutMs, maxOutputBytes);
            String output = StringUtils.defaultString(result.getStdout());
            if (StringUtils.isNotBlank(result.getStderr())) {
                output += "\n" + result.getStderr();
            }
            if (!baseline.isEmpty()) {
                output = excludeBaseline(output, baseline);
            }
            if (result.isOutputTruncated()) {
                output = TRUNCATED + output;
            }
            if (!result.isSuccess()) {
                return "应用日志采集失败 (exit " + result.getExitCode() + "): " + output;
            }
            return StringUtils.isBlank(output) ? "暂无应用日志" : output;
        } catch (IOException | RuntimeException e) {
            return "应用日志采集异常: " + e.getMessage();
        }
    }

    // --no-trunc 保留 service.slot.taskId@node 前缀；无前缀的 Docker 错误信息仍需保留。
    private String excludeBaseline(String output, Set<String> baseline) throws IOException {
        StringBuilder current = new StringBuilder();
        BufferedReader lines = new BufferedReader(new StringReader(output));
        String line;
        while ((line = lines.readLine()) != null) {
            int separator = line.indexOf('|');
            int at = line.indexOf('@');
            if (at > 0 && at < separator) {
                int dot = line.lastIndexOf('.', at);
                if (dot >= 0 && baseline.contains(line.substring(dot + 1, at))) {
                    continue;
                }
            }
            current.append(line).append('\n');
        }
        return current.toString();
    }
}
