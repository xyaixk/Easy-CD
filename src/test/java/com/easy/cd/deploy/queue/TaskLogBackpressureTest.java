package com.easy.cd.deploy.queue;

import com.easy.cd.auth.SessionManager;
import com.easy.cd.mapper.DeployTaskMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TaskLogBackpressureTest {

    @Test
    void blockedSubscriberDoesNotQueueFramesOrDelayOtherSubscribers() throws Exception {
        DeployTaskQueueService queue = mock(DeployTaskQueueService.class);
        DeployTaskMapper tasks = mock(DeployTaskMapper.class);
        TaskLogWebSocketHandler handler = new TaskLogWebSocketHandler(queue, tasks,
                mock(TaskLogAccess.class), new SessionManager(), new ObjectMapper());
        TaskLogContext log = new TaskLogContext(ignored -> { });
        when(queue.runningLog(41L)).thenReturn(log);
        when(tasks.selectEnvironmentId(41L)).thenReturn(8L);
        TaskLogContext.bind(log);
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            TaskLogContext.stream("initial");
            WebSocketSession slow = subscribe(handler, "slow");
            doAnswer(invocation -> {
                writing.countDown();
                release.await(5, TimeUnit.SECONDS);
                return null;
            }).when(slow).sendMessage(any());
            handler.dispatch();
            assertTrue(writing.await(2, TimeUnit.SECONDS));
            WebSocketSession fast = subscribe(handler, "fast");
            TaskLogContext.stream("next");
            for (int i = 0; i < 100; i++) handler.dispatch();
            verify(fast, timeout(1500)).sendMessage(argThat(message ->
                    message.getPayload().toString().contains("next")));
            verify(slow, times(1)).sendMessage(any());
        } finally {
            release.countDown();
            handler.shutdown();
            TaskLogContext.unbind();
        }
    }

    private WebSocketSession subscribe(TaskLogWebSocketHandler handler, String id) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(session, new TextMessage("{\"taskId\":41}"));
        return session;
    }
}
