package com.easy.cd.deploy.queue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TaskLogStreamTest {
    @AfterEach
    void cleanup() {
        TaskLogContext.unbind();
    }

    @Test
    void liveSlicesPrecedeBatchAndTerminalWriteCannotBeOverwrittenByLaterTick() {
        List<String> writes = new ArrayList<>();
        TaskLogContext log = new TaskLogContext(writes::add);
        TaskLogContext.bind(log);
        TaskLogContext.stream("docker pull registry/test");
        TaskLogContext.stream("started --token private");
        assertTrue(writes.isEmpty());
        TaskLogContext.Slice first = log.slice(-1, 0, 12);
        assertTrue(first.isReset());
        assertTrue(first.isMore());
        TaskLogContext.Slice rest = log.slice(first.getRevision(), first.getText().length(), 100);
        assertFalse(rest.isReset());
        assertFalse(rest.isMore());
        assertEquals("docker pull registry/test\nstarted --token ***\n", first.getText() + rest.getText());
        log.flushPending();
        log.flushPending();
        assertEquals(Collections.singletonList(log.content()), writes);
        TaskLogContext.stream("exit");
        assertTrue(log.finish().endsWith("exit\n"));
        log.flushPending();
        assertEquals(1, writes.size());
    }

    @Test
    void rewoundHistoryForcesResetAndOffsetsNeverSplitUtf16() {
        TaskLogContext log = new TaskLogContext(ignored -> { });
        TaskLogContext.bind(log);
        TaskLogContext.stream("a🚀b");
        TaskLogContext.Slice first = log.slice(-1, 0, 2);
        assertEquals("a", first.getText());
        assertTrue(log.slice(first.getRevision(), 2, 10).isReset());
        assertTrue(log.slice(first.getRevision(), 100, 10).isReset());
        String block = String.join("", Collections.nCopies(20000, "a"));
        for (int i = 0; i < 51; i++) TaskLogContext.stream(block);
        TaskLogContext.saveDiagnostics("snapshot");
        assertTrue(log.slice(first.getRevision(), 1, 10).isReset());
        assertTrue(log.content().contains("snapshot"));
    }

    @Test
    void truncationDoesNotLeaveAnOrphanedSurrogateInTheDatabaseOrSocket() {
        TaskLogContext log = new TaskLogContext(ignored -> { });
        TaskLogContext.bind(log);
        String prefix = String.join("", Collections.nCopies(19_999, "a"));
        TaskLogContext.stream(prefix + "🚀");
        assertTrue(log.content().startsWith(prefix + "\n...[输出过长已截断]"));
        assertEquals(log.content(), log.slice(-1, 0, Integer.MAX_VALUE).getText());
    }

    @Test
    void databaseWaitDoesNotBlockLiveReadersOrSsh() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskLogContext log = new TaskLogContext(s -> {
            started.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        TaskLogContext.bind(log);
        TaskLogContext.stream("a");
        Thread writer = new Thread(log::flushPending);
        writer.start();
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            TaskLogContext.stream("b");
            assertEquals("a\nb\n", log.content());
            assertTrue(writer.isAlive());
        } finally {
            release.countDown();
            writer.join(1000);
        }
    }
}
