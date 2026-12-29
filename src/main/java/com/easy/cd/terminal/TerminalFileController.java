package com.easy.cd.terminal;

import com.easy.cd.auth.AuthContext;
import com.easy.cd.auth.LoginUser;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static com.easy.cd.terminal.TerminalFiles.Failure;

@Slf4j
@RestController
@RequestMapping("/terminal/files")
@RequiredArgsConstructor
public class TerminalFileController {
    private static final String SESSION = "X-Terminal-Session";
    private final HostTerminalWebSocketHandler hosts;
    private final TerminalWebSocketHandler containers;

    private TerminalFileSession session(String key) {
        LoginUser user = AuthContext.getCurrentUser();
        TerminalFileSession found = hosts.files(key, user);
        if (found == null) found = containers.files(key, user);
        if (found == null) throw new Failure(410, "终端会话已失效，请重新连接");
        return found;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(@RequestHeader(SESSION) String key,
                                                   @RequestParam(defaultValue = "") String path) throws Exception {
        try (TerminalFiles files = session(key).open()) {
            String dir = TerminalFiles.path(path.isEmpty() ? files.home() : path);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", dir);
            result.put("entries", files.list(dir));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
        }
    }

    @PutMapping(consumes = "application/octet-stream")
    public Map<String, String> upload(@RequestHeader(SESSION) String key, @RequestParam UUID transfer,
                                      @RequestParam String directory, @RequestParam String name,
                                      @RequestParam(defaultValue = "ask") String policy, @RequestParam long size,
                                      HttpServletRequest request) throws Exception {
        TerminalFileSession target = session(key);
        if (request.getContentLengthLong() >= 0 && size != request.getContentLengthLong()) {
            throw new Failure(400, "上传大小不匹配");
        }
        try (TerminalFiles files = target.open()) {
            target.register(transfer, files);
            try {
                InputStream input = new FilterInputStream(request.getInputStream()) {
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        if (files.cancelled) throw new IOException("上传已取消");
                        return super.read(b, off, len);
                    }
                };
                String saved = TerminalFiles.upload(files, directory, name, policy, input, size,
                        () -> session(key) != target);
                audit("上传", target, saved, size);
                return Collections.singletonMap("path", saved);
            } finally {
                target.finish(transfer, files);
            }
        }
    }

    @DeleteMapping("/transfer")
    public void cancel(@RequestHeader(SESSION) String key, @RequestParam UUID transfer) {
        session(key).cancel(transfer);
    }

    @GetMapping("/download")
    public void download(@RequestHeader(SESSION) String key, @RequestParam String path,
                         HttpServletResponse response) throws Exception {
        TerminalFileSession target = session(key);
        String name = TerminalFiles.path(path);
        try (TerminalFiles files = target.open()) {
            TerminalFiles.Entry entry = files.stat(name);
            if (entry == null || !"file".equals(entry.getType())) throw new Failure(404, "只能下载现有普通文件");
            response.setContentType("application/octet-stream");
            response.setHeader("Content-Disposition", "attachment");
            response.setHeader("Cache-Control", "no-store");
            response.setContentLengthLong(entry.getSize());
            files.read(name, response.getOutputStream(), entry.getSize());
            audit("下载", target, name, entry.getSize());
        }
    }

    private void audit(String action, TerminalFileSession target, String path, long size) {
        LoginUser user = AuthContext.getCurrentUser();
        log.info("终端文件{}: userId={}, target={}, path={}, bytes={}", action,
                user == null ? "anonymous" : user.getUserId(), target.auditTarget, path, size);
    }

    @ExceptionHandler(Exception.class)
    public void error(Exception error, HttpServletResponse response) throws IOException {
        int code = 502;
        String message = "文件传输失败，请检查终端连接与读写权限";
        if (error instanceof Failure) {
            code = ((Failure) error).status;
            message = error.getMessage();
        } else if (error instanceof SftpException) {
            int id = ((SftpException) error).id;
            if (id == ChannelSftp.SSH_FX_NO_SUCH_FILE) {
                code = 404;
                message = "文件或目录不存在";
            } else if (id == ChannelSftp.SSH_FX_PERMISSION_DENIED) {
                code = 403;
                message = "当前 SSH 账号没有该路径的访问权限";
            }
        }
        log.warn("终端文件请求失败: status={}, cause={}", code, error.getClass().getSimpleName());
        if (response.isCommitted()) return;
        response.reset();
        response.setStatus(code);
        response.setContentType("text/plain;charset=UTF-8");
        response.getOutputStream().write(message.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
