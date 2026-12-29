package com.easy.cd.terminal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TerminalFilesTest {
    private final TerminalFiles files = mock(TerminalFiles.class);
    private final ByteArrayInputStream content = new ByteArrayInputStream(new byte[] {0, 1, -1});

    @ParameterizedTest
    @ValueSource(strings = {"../escape", "/absolute", "a//b", "a/../b", "a/.", "a\\b", "a\nb", "", "a/"})
    void rejectsInvalidUploadNamesBeforeRemoteIo(String name) {
        assertThrows(TerminalFiles.Failure.class, () -> upload(name, "ask"));
        verifyNoInteractions(files);
    }

    @Test
    void preservesRelativeFoldersAndPublishesOnlyAfterWriting() throws Exception {
        assertEquals("/opt/服务/a b.jar", upload("服务/a b.jar", "ask"));
        verify(files).mkdir("/opt/服务");
        verify(files).publish(startsWith("/opt/服务/.easy-cd-"), eq("/opt/服务/a b.jar"), eq(false));
    }

    @Test
    void existingFileNeedsExplicitResolution() throws Exception {
        when(files.stat("/opt/data.txt")).thenReturn(new TerminalFiles.Entry("data.txt", "file", 5, 0));
        assertEquals(409, assertThrows(TerminalFiles.Failure.class, () -> upload("data.txt", "ask")).status);
        verify(files, never()).write(anyString(), any(), anyLong());
        assertEquals("/opt/data (1).txt", upload("data.txt", "rename"));
        assertEquals("/opt/data.txt", upload("data.txt", "overwrite"));
        verify(files).publish(anyString(), eq("/opt/data.txt"), eq(true));
    }

    @Test
    void refusesSymlinksAndCleansPartialUpload() throws Exception {
        when(files.stat("/opt/link")).thenReturn(new TerminalFiles.Entry("link", "other", 0, 0));
        assertThrows(TerminalFiles.Failure.class, () -> upload("link/child", "overwrite"));
        assertThrows(TerminalFiles.Failure.class, () -> upload("link", "overwrite"));
        doThrow(new IOException()).when(files).write(anyString(), any(), anyLong());
        assertThrows(IOException.class, () -> upload("file", "ask"));
        verify(files).remove(startsWith("/opt/.easy-cd-"));
        verify(files, never()).publish(anyString(), anyString(), anyBoolean());
    }

    @Test
    void cancellationBeforeCommitNeverPublishes() throws Exception {
        assertThrows(TerminalFiles.Failure.class, () ->
                TerminalFiles.upload(files, "/opt", "file", "ask", content, 3, () -> true));
        verify(files).remove(endsWith(".part"));
        verify(files, never()).publish(anyString(), anyString(), anyBoolean());
    }

    @Test
    void enforcesExactByteCount() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> TerminalFiles.copy(content, out, 4));
        assertArrayEquals(new byte[]{0, 1, -1}, out.toByteArray());
        assertThrows(IOException.class, () -> TerminalFiles.copy(new ByteArrayInputStream(new byte[]{1}), out, 0));
    }

    @Test
    void rejectsUntrustedContainerIdsAndQuotesPathArguments() {
        assertThrows(IllegalArgumentException.class, () -> new ContainerFiles(null, "not a container"));
        assertEquals("'a'\\''b $c; d'", ContainerFiles.quote("a'b $c; d"));
        assertEquals("/tmp/文 件", TerminalFiles.path("/tmp/文 件/"));
        assertThrows(TerminalFiles.Failure.class, () -> TerminalFiles.path("../tmp"));
    }

    private String upload(String name, String policy) throws Exception {
        return TerminalFiles.upload(files, "/opt", name, policy, content, 3, () -> false);
    }
}
