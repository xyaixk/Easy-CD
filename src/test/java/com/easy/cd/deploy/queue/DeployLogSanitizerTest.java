package com.easy.cd.deploy.queue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DeployLogSanitizerTest {

    @AfterEach
    void clearContext() {
        TaskLogContext.unbind();
    }

    @Test
    void masksCommandOptionsWithoutHidingOtherArgumentsOrFollowingLines() {
        String command = "java --password demo-value --TOKEN\t'long token' --api-key \"api key\""
                + " --client-secret=top-secret --db.password alternate --port 8080\n"
                + "token expired; --password-stdin\n--password \nstatus: failed";
        String masked = DeployLogSanitizer.mask(command);
        assertEquals("java --password *** --TOKEN\t*** --api-key ***"
                + " --client-secret=*** --db.password *** --port 8080\n"
                + "token expired; --password-stdin\n--password \nstatus: failed", masked);
        assertEquals(masked, DeployLogSanitizer.mask(masked));
    }

    @Test
    void masksEscapedSpacesQuotesAndTruncatedArguments() {
        for (String value : new String[]{"part\\ one", "\"part\\\" two\"", "'part'\\'' three'",
                "'part four'", "part\" five\"tail", "\\\"part six\\\""}) {
            assertEquals("run --access_key *** --verbose",
                    DeployLogSanitizer.mask("run --access_key " + value + " --verbose"));
        }
        assertEquals("--token ***\nnext line", DeployLogSanitizer.mask("--token \"not closed\nnext line"));
        assertEquals("--args 'java --token ***' --port 80",
                DeployLogSanitizer.mask("--args 'java --token '\\''my secret'\\''' --port 80"));
        assertEquals("--password --token ***", DeployLogSanitizer.mask("--password --token privateValue"));
    }

    @Test
    void preservesOuterQuotesAndFollowingOptions() {
        String args = "docker service update --args 'java --token privateValue' --replicas 3 --force SERVICE";
        String json = "{\"Args\":[\"--password=privateValue\",\"--port\",\"80\"],\"Node\":\"worker\"}";
        String split = "{\"Args\":[\"--password\",\"privateValue\",\"--verbose\"]}";
        for (String input : new String[]{args, json, split, "--args \"java --token privateValue\" --force"}) {
            String expected = input.replace("privateValue", "***");
            assertEquals(expected, DeployLogSanitizer.mask(input));
            assertEquals(expected, DeployLogSanitizer.mask(expected));
        }
    }

    @Test
    void masksEscapedJsonValuesAndKeepsFollowingElements() {
        String json = "{\"Args\":[\"--password=a\\\" b\",\"--token\",\"c\\\" d\",\"--port\",\"80\"]}";
        assertEquals("{\"Args\":[\"--password=***\",\"--token\",\"***\",\"--port\",\"80\"]}",
                DeployLogSanitizer.mask(json));
        assertEquals("can't run --token *** --port 80",
                DeployLogSanitizer.mask("can't run --token 'private value' --port 80"));
    }

    @Test
    void keepsExistingSecretFormsMasked() {
        String input = "http://user:privateValue@server --env 'DB_PASSWORD=privateValue with spaces'\n"
                + "Authorization: Bearer privateValue\nBasic privateValue\n{\"token\":\"privateValue\"}";
        String masked = DeployLogSanitizer.mask(input);
        assertFalse(masked.contains("privateValue"));
        assertFalse(masked.contains("with spaces"));
        assertTrue(masked.contains("user:***@server"));
        assertNull(DeployLogSanitizer.mask(null));
        assertEquals("", DeployLogSanitizer.mask(""));
    }

    @Test
    void handlesLargeEscapedValueWithoutRecursiveMatching() {
        String value = String.join("", Collections.nCopies(40_000, "abc\\ "));
        assertEquals("--pwd *** --port 80", DeployLogSanitizer.mask("--pwd " + value + " --port 80"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void masksIncrementalWritesAndLocalFallback(CapturedOutput output) {
        List<String> writes = new ArrayList<>();
        TaskLogContext context = new TaskLogContext(content -> {
            writes.add(content);
            if (content.contains("worker-01")) {
                throw new IllegalStateException("offline");
            }
        });
        TaskLogContext.bind(context);
        TaskLogContext.append("java --password privateValue --port 8080");
        TaskLogContext.saveDiagnostics("worker-01 --token \"privateValue trailingValue\"\n");

        assertTrue(writes.get(0).contains("--password *** --port 8080"));
        assertTrue(writes.size() > 1);
        assertTrue(output.getAll().contains("worker-01 --token ***"));
        for (String content : writes) {
            assertFalse(content.contains("privateValue"));
            assertFalse(content.contains("trailingValue"));
        }
        assertFalse(output.getAll().contains("privateValue"));
        assertFalse(output.getAll().contains("trailingValue"));
    }
}
