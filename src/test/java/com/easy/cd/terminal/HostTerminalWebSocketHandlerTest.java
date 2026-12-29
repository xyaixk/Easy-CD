package com.easy.cd.terminal;

import com.easy.cd.auth.LoginUser;
import com.easy.cd.auth.SessionManager;
import com.easy.cd.entity.Environment;
import com.easy.cd.mapper.EnvironmentMapper;
import com.easy.cd.monitor.discovery.NodeDiscoveryService;
import com.easy.cd.monitor.entity.HostInfo;
import com.easy.cd.monitor.mapper.HostInfoMapper;
import com.easy.cd.util.SshExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HostTerminalWebSocketHandlerTest {
    private final SessionManager sessions = new SessionManager();
    private final HostInfoMapper hosts = mock(HostInfoMapper.class);
    private final EnvironmentMapper environments = mock(EnvironmentMapper.class);
    private final NodeDiscoveryService discovery = mock(NodeDiscoveryService.class);
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final WebSocketSession socket = mock(WebSocketSession.class);
    private final ChannelShell shell = mock(ChannelShell.class);
    private final Session terminalSession = mock(Session.class);
    private final HostTerminalWebSocketHandler handler = new HostTerminalWebSocketHandler(
            sessions, hosts, environments, new TerminalTargetHostResolver(discovery), ssh, new ObjectMapper());
    private final String token = sessions.createSession(LoginUser.builder().username("operator").userId(7L).build());
    private final HostInfo host = new HostInfo();
    private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
    private final PipedOutputStream output = new PipedOutputStream();

    @BeforeEach
    void setup() throws Exception {
        when(socket.getId()).thenReturn("socket");
        when(socket.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(socket);
        host.setEnvironmentId(3L);
        host.setIp("192.0.2.8");
        host.setSwarmNodeId("node");
        when(hosts.selectById(8L)).thenReturn(host);
        Environment env = new Environment();
        env.setId(3L);
        env.setNeedLogin(false);
        env.setConfig("{\"swarmManagerHosts\":[{\"host\":\"192.0.2.1\",\"username\":\"ops\"}]}");
        when(environments.selectById(3L)).thenReturn(env);
        NodeDiscoveryService.NodeInfo node = new NodeDiscoveryService.NodeInfo();
        node.setNodeId("node");
        node.setIp(host.getIp());
        when(discovery.discover(env)).thenReturn(Collections.singletonList(node));
        when(discovery.refresh(env)).thenReturn(Collections.singletonList(node));
        when(ssh.newShellChannel(any())).thenReturn(shell);
        when(shell.getSession()).thenReturn(terminalSession);
        when(shell.getOutputStream()).thenReturn(stdin);
        when(shell.getInputStream()).thenReturn(new PipedInputStream(output));
    }

    @AfterEach
    void close() throws Exception {
        handler.destroy();
        output.close();
    }

    private void send(String data) throws Exception {
        handler.handleTextMessage(socket, new TextMessage(data));
    }

    private void connect() throws Exception {
        send("{\"hostId\":8,\"token\":\"" + token + "\",\"ip\":\"192.0.2.77\",\"environmentId\":5}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"hostId\":8}", "{\"hostId\":8,\"token\":\"invalid\"}", "0input", "null"})
    void rejectsUnauthenticatedOrMalformedFirstFrameBeforeHostLookup(String data) throws Exception {
        send(data);
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(hosts, environments, discovery, ssh);
    }

    @Test
    void authenticatedUserGetsOnlyStoredNodeAndInteractivePty() throws Exception {
        connect();
        verify(discovery).refresh(any());
        verify(discovery, never()).discover(any());
        verify(ssh).newShellChannel(argThat(h -> "ops@192.0.2.8:22".equals(h.getKey())));
        verify(shell).setPtyType("xterm-256color");
        verify(shell).connect(anyInt());
        verify(socket).sendMessage(new TextMessage("ready"));
        send("1{\"cols\":120,\"rows\":36}");
        verify(shell).setPtySize(120, 36, 960, 576);
        send("0测试\r");
        assertEquals("测试\r", stdin.toString("UTF-8"));
        handler.afterConnectionClosed(socket, CloseStatus.NORMAL);
        handler.destroy();
        verify(shell).disconnect();
        verify(terminalSession).disconnect();
    }

    @Test
    void cancelsInFlightTransferBeforeDisconnectingTheShellSession() throws Exception {
        send("{\"hostId\":8,\"token\":\"" + token + "\",\"files\":true}");
        org.mockito.ArgumentCaptor<TextMessage> frames = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(socket, times(2)).sendMessage(frames.capture());
        String key = frames.getValue().getPayload().substring("files:".length());
        TerminalFiles transfer = mock(TerminalFiles.class);
        handler.files(key, sessions.getByToken(token)).register(UUID.randomUUID(), transfer);
        handler.afterConnectionClosed(socket, CloseStatus.NORMAL);

        org.mockito.InOrder order = inOrder(transfer, terminalSession);
        order.verify(transfer).close();
        order.verify(terminalSession).disconnect();
    }

    @Test
    void fileSessionBelongsToLiveTerminalAndItsOriginalLogin() throws Exception {
        send("{\"hostId\":8,\"token\":\"" + token + "\",\"files\":true}");
        org.mockito.ArgumentCaptor<TextMessage> frames = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(socket, times(2)).sendMessage(frames.capture());
        String key = frames.getValue().getPayload().substring("files:".length());
        LoginUser operator = sessions.getByToken(token);
        assertNotNull(handler.files(key, operator));
        assertNull(handler.files(key, null));
        assertNull(handler.files("socket", operator));
        sessions.remove(token);
        assertNull(handler.files(key, operator));
        handler.afterConnectionClosed(socket, CloseStatus.NORMAL);
        assertNull(handler.files(key, operator));
    }

    @Test
    void rejectsReusedIpEvenWhenCachedNodeStillMatches() throws Exception {
        NodeDiscoveryService.NodeInfo replacement = new NodeDiscoveryService.NodeInfo();
        replacement.setIp(host.getIp());
        replacement.setNodeId("replacement");
        when(discovery.refresh(any())).thenReturn(Collections.singletonList(replacement));
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh);
    }

    @Test
    void failedRefreshDoesNotFallBackToCachedNode() throws Exception {
        when(discovery.refresh(any())).thenReturn(Collections.emptyList());
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh);
    }

    @Test
    void rejectsMissingOrChangedNodeWithoutManagerFallback() throws Exception {
        host.setSwarmNodeId("old-node");
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh);
    }

    @Test
    void rejectsAddressChangeEvenIfNodeIdMatches() throws Exception {
        host.setIp("192.0.2.55");
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh);
    }

    @Test
    void missingIpCannotRedirectToDefaultManager() throws Exception {
        host.setIp(" ");
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(discovery, ssh);
    }

    @Test
    void missingEnvironmentIsRejected() throws Exception {
        when(environments.selectById(3L)).thenReturn(null);
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(discovery, ssh);
    }

    @Test
    void logoutDuringConnectReleasesShellWithoutSendingReady() throws Exception {
        doAnswer(call -> {
            sessions.remove(token);
            return null;
        }).when(shell).connect(anyInt());
        connect();
        verify(shell).disconnect();
        verify(terminalSession).disconnect();
        verify(socket, never()).sendMessage(any());
        verify(socket).close(argThat(status -> status.getCode() == 1008));
    }

    @Test
    void rejectsSecondHandshakeAndStopsAcceptingInput() throws Exception {
        connect();
        connect();
        send("0data");
        verify(ssh, times(1)).newShellChannel(any());
        verify(shell).disconnect();
        assertEquals(0, stdin.size());
    }

    @Test
    void transportFailureReleasesShellOnlyOnce() throws Exception {
        connect();
        handler.handleTransportError(socket, new IllegalStateException());
        handler.afterConnectionClosed(socket, CloseStatus.SERVER_ERROR);
        verify(shell).disconnect();
        verify(terminalSession).disconnect();
    }

    @Test
    void rejectsMissingHost() throws Exception {
        when(hosts.selectById(8L)).thenReturn(null);
        connect();
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh, environments);
    }

    @Test
    void rejectsRevokedTokenEvenInPublicEnvironment() throws Exception {
        connect();
        sessions.remove(token);
        send("0data");
        assertEquals(0, stdin.size());
        verify(shell).disconnect();
        verify(socket).close(argThat(status -> status.getCode() == 1008));
    }

    @Test
    void idleClientIsClosedOnLogoutWithoutWaitingForInput() throws Exception {
        connect();
        sessions.remove(token);
        handler.expireSessions(System.nanoTime());
        verify(shell).disconnect();
    }

    @Test
    void expiresIdleShellAndReleasesChannel() throws Exception {
        connect();
        handler.expireSessions(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
        verify(shell).disconnect();
        verify(socket).close(any(CloseStatus.class));
    }

    @Test
    void expiresMissingHandshake() throws Exception {
        handler.expireSessions(System.nanoTime() + TimeUnit.SECONDS.toNanos(15));
        verify(socket).close(any(CloseStatus.class));
        verifyNoInteractions(ssh);
    }

    @Test
    void forwardsBinaryOutputAndClosesAtEof() throws Exception {
        when(shell.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[] {1, 2}));
        connect();
        verify(socket, timeout(2000)).close(CloseStatus.NORMAL);
        verify(socket).sendMessage(new BinaryMessage(new byte[] {1, 2}));
        verify(shell).disconnect();
        verify(terminalSession).disconnect();
    }

    @Test
    void releasesChannelAndDoesNotExposeConnectionDetailsOnFailure() throws Exception {
        doThrow(new JSchException("secret")).when(shell).connect(anyInt());
        connect();
        verify(shell).disconnect();
        verify(terminalSession).disconnect();
        verify(socket).close(argThat(status -> status.getCode() == 1011 && !status.getReason().contains("secret")));
        verify(socket, never()).sendMessage(any());
    }
}
