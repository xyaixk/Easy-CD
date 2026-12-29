package com.easy.cd.terminal;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Timeout(5)
class TerminalTransferTest {
    private final Session ssh = mock(Session.class);
    private final ChannelExec exec = mock(ChannelExec.class);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timeoutClosesBlockedContainerReadOrWrite(boolean upload) throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        when(ssh.openChannel("exec")).thenReturn(exec);
        doAnswer(call -> {
            disconnected.countDown();
            return null;
        }).when(exec).disconnect();
        InputStream stdout = mock(InputStream.class);
        OutputStream stdin = mock(OutputStream.class);
        when(exec.getInputStream()).thenReturn(stdout);
        when(exec.getOutputStream()).thenReturn(stdin);
        when(stdout.read(any(byte[].class))).thenAnswer(call -> {
            assertTrue(disconnected.await(2, TimeUnit.SECONDS));
            throw new IOException("disconnected");
        });
        doAnswer(call -> {
            assertTrue(disconnected.await(2, TimeUnit.SECONDS));
            throw new IOException("disconnected");
        }).when(stdin).write(any(byte[].class), anyInt(), anyInt());

        ContainerFiles files = new ContainerFiles(ssh, "abc123", 100);
        TerminalFiles.Failure error = assertThrows(TerminalFiles.Failure.class, () -> {
            if (upload) files.write("/tmp/test", new ByteArrayInputStream(new byte[1]), 1);
            else files.stat("/tmp");
        });
        assertEquals(504, error.status);
        verify(ssh, never()).disconnect();
    }

    @Test
    void terminalCloseCleansBlockedUploadThroughAnotherChannelBeforeSshDisconnect() throws Exception {
        ChannelSftp write = mock(ChannelSftp.class);
        ChannelSftp cleanup = mock(ChannelSftp.class);
        when(ssh.isConnected()).thenReturn(true);
        when(ssh.openChannel("sftp")).thenReturn(write, cleanup);
        when(write.lstat("/tmp/data")).thenThrow(new SftpException(2, "absent"));
        TerminalFileSession session = new TerminalFileSession(ssh, null, "host");
        UUID id = UUID.randomUUID();
        try (TerminalFiles files = session.open()) {
            session.register(id, files);
            when(write.put(anyString())).thenAnswer(call -> {
                session.shutdown();
                ssh.disconnect();
                throw new IOException("disconnected");
            });
            assertThrows(IOException.class, () -> TerminalFiles.upload(files, "/tmp", "data", "ask",
                    new ByteArrayInputStream(new byte[1]), 1, () -> false));
            session.finish(id, files);
        }
        InOrder order = inOrder(write, cleanup, ssh);
        order.verify(write).disconnect();
        order.verify(cleanup).rm(startsWith("/tmp/.easy-cd-"));
        order.verify(ssh).disconnect();
        verify(write, never()).rename(anyString(), anyString());
        assertThrows(TerminalFiles.Failure.class, session::open);
    }

    @Test
    void explicitCancellationClosesOnlyTheSelectedContainerTransfer() throws Exception {
        TerminalFileSession session = new TerminalFileSession(ssh, "abc123", "container");
        UUID id = UUID.randomUUID();
        ContainerFiles blocked = new ContainerFiles(ssh, "abc123");
        TerminalFiles other = mock(TerminalFiles.class);
        session.register(id, blocked);
        session.register(UUID.randomUUID(), other);
        when(ssh.openChannel("exec")).thenReturn(exec);
        InputStream stdout = mock(InputStream.class);
        when(exec.getInputStream()).thenReturn(stdout);
        when(stdout.read(any(byte[].class))).thenAnswer(call -> {
            session.cancel(id);
            verify(exec, timeout(1000)).disconnect();
            throw new IOException("cancelled");
        });
        assertThrows(IOException.class, () -> blocked.stat("/tmp"));
        assertTrue(blocked.cancelled);
        verifyNoInteractions(other);
        verify(ssh, never()).disconnect();
    }

    @Test
    void containerReplaceChecksOwnerAndPermissionsBeforeRename() throws Exception {
        when(ssh.openChannel("exec")).thenReturn(exec);
        when(exec.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(exec.isClosed()).thenReturn(true);
        when(exec.getExitStatus()).thenReturn(18);
        ContainerFiles files = new ContainerFiles(ssh, "abc123");
        assertEquals(422, assertThrows(TerminalFiles.Failure.class,
                () -> files.publish("/tmp/part", "/tmp/target", true)).status);
        verify(exec).setCommand(argThat((String command) -> command.contains("stat -c %u:%g")
                && command.contains("chmod") && command.indexOf("chmod") < command.indexOf("mv -fT")));
    }
}
