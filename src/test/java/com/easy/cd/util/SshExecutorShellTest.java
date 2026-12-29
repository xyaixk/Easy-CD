package com.easy.cd.util;

import com.easy.cd.util.SshExecutor.SshHost;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SshExecutorShellTest {
    private final SshExecutor executor = spy(new SshExecutor());
    private final SshHost host = new SshHost("manager", 22, "ops", null, null);

    @Test
    void terminalsAreIndependentOfEachOtherAndOfCommandInvalidation() throws Exception {
        Session pooled = mock(Session.class);
        Session first = mock(Session.class);
        Session second = mock(Session.class);
        doReturn(pooled, first, second).when(executor).connectSession(host);
        when(pooled.isConnected()).thenReturn(true);
        ChannelExec command = mock(ChannelExec.class);
        when(command.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(command.getExtInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(command.isClosed()).thenReturn(true);
        when(pooled.openChannel("exec")).thenReturn(command).thenThrow(new JSchException("closed"));
        ChannelShell shell1 = mock(ChannelShell.class);
        ChannelShell shell2 = mock(ChannelShell.class);
        when(first.openChannel("shell")).thenReturn(shell1);
        when(second.openChannel("shell")).thenReturn(shell2);

        assertTrue(executor.executeCommand(host, "docker node ls -q").isSuccess());
        assertSame(shell1, executor.newShellChannel(host));
        assertSame(shell2, executor.newShellChannel(host));
        assertFalse(executor.executeCommand(host, "docker node ls -q").isSuccess());
        verify(pooled).disconnect();
        verify(first, never()).disconnect();
        verify(second, never()).disconnect();
    }

    @Test
    void failureBeforeReturningChannelReleasesDedicatedSession() throws Exception {
        Session session = mock(Session.class);
        doReturn(session).when(executor).connectSession(host);
        when(session.openChannel("shell")).thenThrow(new JSchException("closed"));
        assertThrows(JSchException.class, () -> executor.newShellChannel(host));
        verify(session).disconnect();
    }
}
