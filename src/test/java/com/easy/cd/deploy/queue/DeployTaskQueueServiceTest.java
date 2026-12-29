package com.easy.cd.deploy.queue;

import com.easy.cd.entity.DeployTask;
import com.easy.cd.mapper.DeployTaskMapper;
import com.easy.cd.service.ServiceStatusSyncService;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DeployTaskQueueServiceTest {

    @Test
    void exposesOneLiveBufferUntilTerminalWriteAndBatchesSshLines() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        DeployTaskLogService writer = mock(DeployTaskLogService.class);
        DeployTask task = task("UPDATE");
        when(mapper.selectById(41L)).thenReturn(task);
        when(mapper.updateById(any(DeployTask.class))).thenReturn(1);
        DeployTaskQueueService queue = new DeployTaskQueueService(mapper,
                mock(ServiceStatusSyncService.class), writer);
        queue.runTask(41L, () -> {
            TaskLogContext.stream("step 1");
            TaskLogContext.stream("step 2");
            assertEquals("step 1\nstep 2\n", queue.runningLog(41L).content());
            verifyNoInteractions(writer);
            queue.flushRunningLogs();
            queue.flushRunningLogs();
            TaskLogContext.stream("step 3");
        });
        queue.flushRunningLogs();
        verify(writer).saveCommandLog(41L, "step 1\nstep 2\n");
        org.mockito.Mockito.verifyNoMoreInteractions(writer);
        assertEquals("step 1\nstep 2\nstep 3\n", task.getCommandLog());
        assertNull(queue.runningLog(41L));
        assertFalse(TaskLogContext.active());
    }

    @Test
    void saturatedPoolSkipsIndependentTransactionsButStillPublishesFinalLog() {
        HikariDataSource pool = mock(HikariDataSource.class);
        HikariPoolMXBean stats = mock(HikariPoolMXBean.class);
        when(pool.getHikariPoolMXBean()).thenReturn(stats);
        when(pool.getMaximumPoolSize()).thenReturn(2);
        when(stats.getActiveConnections()).thenReturn(2);
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        DeployTaskLogService independentWriter = mock(DeployTaskLogService.class);
        DeployTask task = task("CREATE");
        when(mapper.selectById(41L)).thenReturn(task);
        when(mapper.updateById(any(DeployTask.class))).thenReturn(1);
        DeployTaskQueueService queue = new DeployTaskQueueService(mapper,
                mock(ServiceStatusSyncService.class), independentWriter);
        queue.setConnectionPool(pool);

        queue.runTask(41L, () -> {
            TaskLogContext.append("创建中");
            TaskLogContext.saveDiagnostics("worker-01");
            TaskLogContext.append("已删除");
            throw new IllegalStateException("未收敛");
        });

        verifyNoInteractions(independentWriter);
        verify(mapper, times(2)).updateById(any(DeployTask.class));
        assertEquals("FAILED", task.getStatus());
        assertTrue(task.getCommandLog().contains("worker-01"));
        assertTrue(task.getCommandLog().contains("已转存本地"));
        assertTrue(task.getCommandLog().contains("已删除"));
    }

    @Test
    void publishesFailureWithoutOverwritingSavedLogIfFullUpdateThrows() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        DeployTask task = task("CREATE");
        when(mapper.selectById(41L)).thenReturn(task);
        when(mapper.updateById(any(DeployTask.class))).thenAnswer(call -> {
            DeployTask patch = call.getArgument(0);
            if ("FAILED".equals(patch.getStatus())) {
                throw new IllegalStateException("packet too large");
            }
            return 1;
        });
        when(mapper.finishActiveTask(any())).thenReturn(1);
        DeployTaskQueueService queue = new DeployTaskQueueService(mapper,
                mock(ServiceStatusSyncService.class), new DeployTaskLogService(mapper));
        queue.runTask(41L, () -> {
            TaskLogContext.saveDiagnostics("worker-01");
            throw new IllegalStateException("启动失败 password=hidden");
        });

        queue.retryTerminalStates();
        ArgumentCaptor<DeployTask> saved = ArgumentCaptor.forClass(DeployTask.class);
        verify(mapper).finishActiveTask(saved.capture());
        DeployTask patch = saved.getValue();
        assertEquals(41L, patch.getId());
        assertEquals("FAILED", patch.getStatus());
        assertNotNull(patch.getFinishedTime());
        assertEquals(task.getFinishedTime(), patch.getFinishedTime());
        assertEquals("启动失败 password=***", patch.getErrorMsg());
        assertNull(patch.getCommandLog());
        assertTrue(task.getCommandLog().contains("worker-01"));
    }

    @Test
    void retriesOnlyTerminalMetadataAfterOutageWithoutRerunningAction() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        DeployTask task = task("UPDATE");
        when(mapper.selectById(41L)).thenReturn(task);
        when(mapper.updateById(any(DeployTask.class))).thenReturn(1, 0);
        when(mapper.finishActiveTask(any()))
                .thenThrow(new IllegalStateException("offline"))
                .thenThrow(new IllegalStateException("still offline"))
                .thenReturn(1);
        DeployTaskQueueService queue = new DeployTaskQueueService(mapper,
                mock(ServiceStatusSyncService.class), new DeployTaskLogService(mapper));
        Runnable action = mock(Runnable.class);
        queue.runTask(41L, action);
        queue.retryTerminalStates();
        queue.retryTerminalStates();
        queue.retryTerminalStates();

        verify(action).run();
        ArgumentCaptor<DeployTask> saved = ArgumentCaptor.forClass(DeployTask.class);
        verify(mapper, times(3)).finishActiveTask(saved.capture());
        assertEquals("SUCCESS", saved.getValue().getStatus());
        assertEquals(task.getFinishedTime(), saved.getValue().getFinishedTime());
        assertNull(saved.getValue().getCommandLog());
    }

    @Test
    void finalWriteRetainsSanitizedSnapshotWhenIncrementalWritesFail() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        DeployTask task = task("CREATE");
        when(mapper.selectById(41L)).thenReturn(task);
        List<String> writes = new ArrayList<>();
        when(mapper.updateById(any(DeployTask.class))).thenAnswer(call -> {
            DeployTask patch = call.getArgument(0);
            if (patch.getStatus() == null) {
                writes.add(patch.getCommandLog());
                return 0;
            }
            return 1;
        });
        DeployTaskQueueService queue = new DeployTaskQueueService(mapper,
                mock(ServiceStatusSyncService.class), new DeployTaskLogService(mapper));
        queue.runTask(41L, () -> {
            TaskLogContext.saveDiagnostics("worker-01\n--env 'DB_PASSWORD=secret with spaces'\n");
            TaskLogContext.append("[补偿状态] 已删除");
            throw new IllegalStateException("未收敛");
        });

        assertEquals(3, writes.size());
        assertTrue(writes.stream().noneMatch(s -> s.contains("secret") || s.contains("spaces")));
        assertEquals("FAILED", task.getStatus());
        assertEquals("未收敛", task.getErrorMsg());
        assertTrue(task.getCommandLog().contains("worker-01"));
        assertTrue(task.getCommandLog().contains("持久化失败"));
        assertTrue(task.getCommandLog().contains("已删除"));
        assertFalse(TaskLogContext.active());
    }

    @Test
    void refreshesServiceBeforePublishingSuccessfulTerminalState() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        ServiceStatusSyncService statusSyncService = mock(ServiceStatusSyncService.class);
        DeployTask task = task("UPDATE");
        List<String> events = new ArrayList<>();
        when(mapper.selectById(41L)).thenReturn(task);
        doAnswer(invocation -> {
            String status = ((DeployTask) invocation.getArgument(0)).getStatus();
            if (status != null) {
                events.add("db:" + status);
            }
            return 1;
        }).when(mapper).updateById(any(DeployTask.class));
        doAnswer(invocation -> {
            events.add("sync:" + invocation.getArgument(2));
            return null;
        }).when(statusSyncService).refreshAfterTask("UPDATE", 9L, true);

        DeployTaskQueueService queueService = new DeployTaskQueueService(mapper, statusSyncService, new DeployTaskLogService(mapper));
        queueService.runTask(41L, () -> events.add("action"));

        assertEquals(Arrays.asList("db:RUNNING", "action", "sync:true", "db:SUCCESS"), events);
    }

    @Test
    void refreshesActualServiceStateBeforePublishingFailure() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        ServiceStatusSyncService statusSyncService = mock(ServiceStatusSyncService.class);
        DeployTask task = task("ROLLBACK");
        List<String> events = new ArrayList<>();
        when(mapper.selectById(41L)).thenReturn(task);
        doAnswer(invocation -> {
            String status = ((DeployTask) invocation.getArgument(0)).getStatus();
            if (status != null) {
                events.add("db:" + status);
            }
            return 1;
        }).when(mapper).updateById(any(DeployTask.class));
        doAnswer(invocation -> {
            events.add("sync:" + invocation.getArgument(2));
            return null;
        }).when(statusSyncService).refreshAfterTask("ROLLBACK", 9L, false);

        DeployTaskQueueService queueService = new DeployTaskQueueService(mapper, statusSyncService, new DeployTaskLogService(mapper));
        queueService.runTask(41L, () -> {
            events.add("action");
            throw new IllegalStateException("deployment failed");
        });

        assertEquals(
                Arrays.asList("db:RUNNING", "action", "sync:false", "db:FAILED"),
                events);
    }

    @Test
    void statusRefreshFailureDoesNotChangeSuccessfulTaskResult() {
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        ServiceStatusSyncService statusSyncService = mock(ServiceStatusSyncService.class);
        DeployTask task = task("UPDATE");
        when(mapper.selectById(41L)).thenReturn(task);
        doAnswer(invocation -> {
            throw new IllegalStateException("status unavailable");
        }).when(statusSyncService).refreshAfterTask("UPDATE", 9L, true);

        DeployTaskQueueService queueService = new DeployTaskQueueService(mapper, statusSyncService, new DeployTaskLogService(mapper));
        queueService.runTask(41L, () -> { });

        assertEquals(DeployTaskQueueService.STATUS_SUCCESS, task.getStatus());
    }

    private DeployTask task(String taskType) {
        DeployTask task = new DeployTask();
        task.setId(41L);
        task.setEnvironmentId(7L);
        task.setServiceId(9L);
        task.setServiceName("api");
        task.setTaskType(taskType);
        task.setStatus(DeployTaskQueueService.STATUS_PENDING);
        return task;
    }
}
