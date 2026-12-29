package com.easy.cd.util;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class SshCommandOutputTest {

    @Test
    void streamsCompleteLinesBeforeExitWithoutBreakingMultibyteTextOrMixingChannels() throws Exception {
        List<String> lines = new ArrayList<>();
        SshCommandOutput output = new SshCommandOutput(0, lines::add);
        String text = "拉取 10%\r拉取 20%\r\n结束";
        ByteArrayInputStream in = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
            @Override public int available() { return Math.min(1, super.available()); }
        };
        assertTrue(output.read(in, bytes("warning\nstderr"), () -> {
            if (in.available() != 0) return false;
            assertEquals(Arrays.asList("warning", "拉取 10%", "拉取 20%"), lines);
            return true;
        }, 1_000));
        assertEquals(Arrays.asList("warning", "拉取 10%", "拉取 20%", "结束", "stderr"), lines);
        assertEquals(text, output.stdout());
        assertEquals("warning\nstderr", output.stderr());
    }

    @Test
    void dropsOversizedUnterminatedSecretAndIsolatesListenerFailures() throws Exception {
        String large = "password=" + String.join("", Collections.nCopies(100_000, "a"));
        List<String> lines = new ArrayList<>();
        SshCommandOutput output = new SshCommandOutput(4096, line -> {
            if (line.equals("throw")) throw new IllegalStateException("subscriber offline");
            lines.add(line);
        });
        assertTrue(output.read(bytes(large + "\nthrow\nnext\n"), bytes(""), () -> true, 1_000));
        assertTrue(lines.get(0).contains("截断"));
        assertEquals("next", lines.get(1));
        assertTrue(output.stdout().contains("throw\nnext\n"));
    }

    @Test
    void retainsCompleteUtf8LinesOnBothStreamsAfterWrapping() throws Exception {
        String large = String.join("", Collections.nCopies(100_000, "前文"));
        String last = "{\"Node\":\"工作节点\"}\n";
        SshCommandOutput output = new SshCommandOutput(64);
        assertTrue(output.read(bytes(large + "password=hidden\n" + last),
                bytes(large + "\r\n最终错误"), () -> true, 1_000));
        assertTrue(output.isTruncated());
        assertEquals(last, output.stdout());
        assertEquals("最终错误", output.stderr());
    }

    @Test
    void exactBoundaryKeepsTheFirstCompleteLineButNeverAnOrphanedSecret() throws Exception {
        SshCommandOutput output = new SshCommandOutput(12);
        assertTrue(output.read(bytes("old\nfirst\nsecond"), bytes("--password verylongsecret"),
                () -> true, 1_000));
        assertEquals("first\nsecond", output.stdout());
        assertEquals("", output.stderr());
        assertTrue(output.isTruncated());
    }

    @Test
    void fullOutputIsUnchangedForExistingCommands() throws Exception {
        String large = String.join("", Collections.nCopies(5_000, "docker service ps\n"));
        SshCommandOutput output = new SshCommandOutput(0);
        assertTrue(output.read(bytes(large), bytes("detail"), () -> true, 1_000));
        assertEquals(large, output.stdout());
        assertEquals("detail", output.stderr());
        assertFalse(output.isTruncated());
    }

    @Test
    void continuousStdoutNeitherStarvesStderrNorPreventsTimeout() throws Exception {
        InputStream continuous = new InputStream() {
            @Override public int available() { return 8192; }
            @Override public int read() { return 'a'; }

            @Override
            public int read(byte[] bytes, int off, int len) {
                Arrays.fill(bytes, off, off + len, (byte) 'a');
                return len;
            }
        };
        SshCommandOutput output = new SshCommandOutput(16_384);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertFalse(output.read(continuous, bytes("stderr\npartial"), () -> false, 30));
        });
        assertEquals("stderr\n", output.stderr());
        assertEquals("", output.stdout());
        assertTrue(output.isTruncated());
    }

    private ByteArrayInputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
