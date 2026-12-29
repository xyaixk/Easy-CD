package com.easy.cd.config;

import com.easy.cd.observability.LogTailWebSocketHandler;
import com.easy.cd.deploy.queue.TaskLogWebSocketHandler;
import com.easy.cd.terminal.HostTerminalWebSocketHandler;
import com.easy.cd.terminal.TerminalWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 配置：
 *   /terminal   Web 终端进入容器 / 服务聚合日志（SSH 链路）
 *   /terminal/host   仅登录用户可用的宿主机 SSH，同源握手、首帧认证
 *   /logs/tail  Loki 实时日志推送代理
 * 实际连接地址 = ws://host:8080/api/xxx（context-path 会拼在前面）
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final TerminalWebSocketHandler terminalWebSocketHandler;
    private final HostTerminalWebSocketHandler hostTerminalWebSocketHandler;
    private final LogTailWebSocketHandler logTailWebSocketHandler;
    private final TaskLogWebSocketHandler taskLogWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(taskLogWebSocketHandler, "/task/logs/live");
        registry.addHandler(hostTerminalWebSocketHandler, "/terminal/host");
        registry.addHandler(terminalWebSocketHandler, "/terminal")
                .setAllowedOrigins("*");
        registry.addHandler(logTailWebSocketHandler, "/logs/tail")
                .setAllowedOrigins("*");
    }
}
