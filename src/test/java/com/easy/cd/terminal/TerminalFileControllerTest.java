package com.easy.cd.terminal;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TerminalFileControllerTest {
    private static final String URL = "/terminal/files";
    private static final String HEADER = "X-Terminal-Session";
    private final HostTerminalWebSocketHandler hosts = mock(HostTerminalWebSocketHandler.class);
    private final TerminalWebSocketHandler containers = mock(TerminalWebSocketHandler.class);
    private final Session ssh = mock(Session.class);
    private final ChannelSftp sftp = mock(ChannelSftp.class);
    private final TerminalFileSession target = new TerminalFileSession(ssh, null, "test");
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TerminalFileController(hosts, containers)).build();
    private final byte[] data = {0, -1, 10};

    @BeforeEach
    void setup() throws Exception {
        when(ssh.isConnected()).thenReturn(true);
        when(ssh.openChannel("sftp")).thenReturn(sftp);
        when(hosts.files(eq(target.key), any())).thenReturn(target);
        when(sftp.getHome()).thenReturn("/home/demo");
    }

    private MockHttpServletRequestBuilder upload() {
        return put(URL).header(HEADER, target.key).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .param("directory", "/tmp").param("name", "a*.txt").param("size", "3")
                .param("transfer", UUID.randomUUID().toString()).content(data);
    }

    @Test
    void missingOrExpiredShellCannotSelectAnotherHost() throws Exception {
        mvc.perform(get(URL).header(HEADER, "unknown").param("hostId", "1")).andExpect(status().isGone());
        when(ssh.isConnected()).thenReturn(false);
        mvc.perform(get(URL).header(HEADER, target.key)).andExpect(status().isGone());
        verify(ssh, never()).openChannel(any());
    }

    @Test
    void listsDefaultSftpDirectoryAndReleasesOnlyFileChannel() throws Exception {
        SftpATTRS dir = mock(SftpATTRS.class);
        when(dir.isDir()).thenReturn(true);
        when(sftp.stat("/home/demo")).thenReturn(dir);
        mvc.perform(get(URL).header(HEADER, target.key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.path").value("/home/demo"))
                .andExpect(jsonPath("$.entries").isArray());
        verify(sftp).disconnect();
        verify(ssh, never()).disconnect();
    }

    @Test
    void streamsBinaryDataAndDoesNotTreatNamesAsGlobs() throws Exception {
        when(sftp.lstat("/tmp/a\\*.txt")).thenThrow(new SftpException(2, "absent"));
        when(sftp.getExtension("posix-rename@openssh.com")).thenReturn("1");
        when(sftp.getExtension("hardlink@openssh.com")).thenReturn("1");
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        when(sftp.put(anyString())).thenReturn(written);
        mvc.perform(upload()).andExpect(status().isOk()).andExpect(jsonPath("$.path").value("/tmp/a*.txt"));
        assertArrayEquals(data, written.toByteArray());
        verify(sftp).hardlink(endsWith(".part"), eq("/tmp/a\\*.txt"));
        verify(sftp).rm(endsWith(".part"));
        verify(sftp, never()).rename(any(), any());
    }

    @Test
    void rejectsUnsupportedPublicationBeforeWriting() throws Exception {
        when(sftp.lstat("/tmp/a\\*.txt")).thenThrow(new SftpException(2, "absent")).thenAnswer(call -> attrs(0600, 7));
        when(sftp.getExtension("posix-rename@openssh.com")).thenReturn("1", (String) null);
        mvc.perform(upload()).andExpect(status().isUnprocessableEntity());
        mvc.perform(upload().param("policy", "overwrite")).andExpect(status().isUnprocessableEntity());
        verify(sftp, never()).put(anyString());
        verify(sftp, never()).rename(anyString(), anyString());
    }

    @Test
    void standardSftpCreatesWithNoClobberRename() throws Exception {
        when(sftp.lstat("/tmp/a\\*.txt")).thenThrow(new SftpException(2, "absent"));
        when(sftp.put(anyString())).thenReturn(new ByteArrayOutputStream());
        mvc.perform(upload()).andExpect(status().isOk());
        verify(sftp).rename(endsWith(".part"), eq("/tmp/a\\*.txt"));
        verify(sftp, never()).hardlink(anyString(), anyString());
    }

    @Test
    void overwritePreservesModeAndRestrictsTemporaryFileBeforeData() throws Exception {
        when(sftp.lstat("/tmp/a\\*.txt")).thenAnswer(call -> attrs(0750, 7));
        when(sftp.getExtension("posix-rename@openssh.com")).thenReturn("1");
        doReturn(attrs(0600, 7), attrs(0750, 7)).when(sftp).lstat(endsWith(".part"));
        ByteArrayOutputStream out = spy(new ByteArrayOutputStream());
        when(sftp.put(anyString())).thenReturn(out);
        mvc.perform(upload().param("policy", "overwrite")).andExpect(status().isOk());
        org.mockito.InOrder order = inOrder(sftp, out);
        order.verify(sftp).chmod(eq(0600), endsWith(".part"));
        order.verify(out).write(any(byte[].class), eq(0), eq(3));
        order.verify(sftp).chmod(eq(0750), endsWith(".part"));
        order.verify(sftp).rename(endsWith(".part"), eq("/tmp/a\\*.txt"));
    }

    @Test
    void overwriteRejectsOwnerChangeAndRemovesPart() throws Exception {
        when(sftp.lstat("/tmp/a\\*.txt")).thenAnswer(call -> attrs(0600, 7));
        when(sftp.getExtension("posix-rename@openssh.com")).thenReturn("1");
        when(sftp.lstat(endsWith(".part"))).thenAnswer(call -> attrs(0600, 8));
        when(sftp.put(anyString())).thenReturn(new ByteArrayOutputStream());
        mvc.perform(upload().param("policy", "overwrite")).andExpect(status().isUnprocessableEntity());
        verify(sftp, never()).rename(anyString(), anyString());
        verify(sftp).rm(endsWith(".part"));
    }

    private SftpATTRS attrs(int mode, int uid) {
        SftpATTRS file = mock(SftpATTRS.class);
        when(file.isReg()).thenReturn(true);
        when(file.getFlags()).thenReturn(SftpATTRS.SSH_FILEXFER_ATTR_UIDGID | SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS);
        when(file.getPermissions()).thenReturn(0100000 | mode);
        when(file.getUId()).thenReturn(uid);
        return file;
    }

    @Test
    void conflictAndDownloadWithSamePath() throws Exception {
        SftpATTRS file = mock(SftpATTRS.class);
        when(file.isReg()).thenReturn(true);
        when(file.getSize()).thenReturn(3L);
        when(sftp.lstat("/tmp/a\\*.txt")).thenReturn(file);
        mvc.perform(upload()).andExpect(status().isConflict());
        when(sftp.get("/tmp/a\\*.txt")).thenReturn(new ByteArrayInputStream(data));
        mvc.perform(get(URL + "/download").param("path", "/tmp/a*.txt").header(HEADER, target.key))
                .andExpect(status().isOk()).andExpect(content().bytes(data))
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(sftp, never()).put(anyString());
    }

    @Test
    void guestUploadsOnlyInsideTheConnectedContainer() throws Exception {
        TerminalFileSession guest = new TerminalFileSession(ssh, "aa1122bb", "demo");
        when(containers.files(guest.key, null)).thenReturn(guest);
        ChannelExec exec = mock(ChannelExec.class);
        when(ssh.openChannel("exec")).thenReturn(exec);
        when(exec.isClosed()).thenReturn(true);
        when(exec.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        when(exec.getOutputStream()).thenReturn(written);
        mvc.perform(put(URL).header(HEADER, guest.key).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .param("directory", "/app").param("name", "a b.bin").param("size", "3")
                .param("transfer", UUID.randomUUID().toString()).param("containerId", "123456").content(data))
                .andExpect(status().isOk()).andExpect(jsonPath("$.path").value("/app/a b.bin"));
        assertArrayEquals(data, written.toByteArray());
        verify(exec).setCommand(startsWith("docker exec -i aa1122bb /bin/sh"));
        verify(exec, times(3)).setCommand(startsWith("docker exec aa1122bb /bin/sh"));
        verify(exec, times(4)).disconnect();
        verify(exec, never()).setPty(true);
        verify(ssh, never()).openChannel("sftp");
    }

    @Test
    void containerDownloadOnlyStreamsRegularFilesAndPreservesBytes() throws Exception {
        TerminalFileSession guest = new TerminalFileSession(ssh, "aa1122bb", "demo");
        when(containers.files(guest.key, null)).thenReturn(guest);
        ChannelExec exec = mock(ChannelExec.class);
        when(ssh.openChannel("exec")).thenReturn(exec);
        when(exec.isClosed()).thenReturn(true);
        when(exec.getInputStream()).thenReturn(
                new ByteArrayInputStream("81a4 3 45".getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(data),
                new ByteArrayInputStream("a1ff 3 45".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(URL + "/download").param("path", "/app/data").header(HEADER, guest.key))
                .andExpect(status().isOk()).andExpect(content().bytes(data));
        mvc.perform(get(URL + "/download").param("path", "/app/link").header(HEADER, guest.key))
                .andExpect(status().isNotFound());
        verify(exec, times(3)).disconnect();
        verify(ssh, never()).openChannel("sftp");
    }

    @Test
    void guestContainerListsThroughOriginalNonPtyChannel() throws Exception {
        TerminalFileSession guest = new TerminalFileSession(ssh, "aa1122bb", "demo");
        when(containers.files(guest.key, null)).thenReturn(guest);
        ChannelExec exec = mock(ChannelExec.class);
        when(ssh.openChannel("exec")).thenReturn(exec);
        when(exec.isClosed()).thenReturn(true);
        String entries = "41ed 4096 123\0logs\0" + "81a4 4 45\0a b.txt\0" + "a1ff 0 45\0link\0";
        when(exec.getInputStream()).thenReturn(new ByteArrayInputStream(entries.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(URL).header(HEADER, guest.key).param("path", "/app").param("containerId", "123456"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].type").value("directory"))
                .andExpect(jsonPath("$.entries[1].name").value("a b.txt"))
                .andExpect(jsonPath("$.entries[2].type").value("other"));
        verify(exec).setCommand(startsWith("docker exec aa1122bb /bin/sh"));
        verify(exec).disconnect();
        verify(ssh, never()).openChannel("sftp");
    }
}
