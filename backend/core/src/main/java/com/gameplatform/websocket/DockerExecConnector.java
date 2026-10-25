package com.gameplatform.websocket;

import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.PtyCapableChannelSession;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * docker exec 交互终端连接器（共享组件）。
 *
 * <p>统一「SSH 建连 + docker exec 交互通道」逻辑，供
 * {@link DockerExecWebSocketHandler}（docker exec 终端页）与
 * {@link InstanceConsoleWebSocketHandler}（实例控制台 docker 分支）复用，
 * 避免两处各写一套 pty/TERM 配置。
 *
 * <p>SSH exec 通道的 stdin 仍可能被 docker CLI 判定为管道，因此用宿主机
 * {@code script(1)} 提供真实 PTY。容器内通过 {@code env} 设置 TERM 并启动
 * 交互 shell；{@code -i} 确保加载提示符和历史行为。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DockerExecConnector {

    private static final String DEFAULT_SHELL_COMMAND =
            "exec env TERM=xterm-256color ${SHELL:-/bin/sh} -i";

    private final DeploymentAccess deployAccess;

    public OpenedExec openInteractive(Host host, String containerId) throws Exception {
        return openInteractive(host, containerId, 120, 30);
    }

    /**
     * 建立 SSH 连接并打开 docker exec 交互通道（分配 pty）。
     *
     * @param initialCols 初始列数
     * @param initialRows 初始行数
     * @return SSH 连接 + 已打开的 exec 通道；调用方负责在关闭会话时一并释放
     */
    public OpenedExec openInteractive(Host host, String containerId, int initialCols, int initialRows)
            throws Exception {
        DeploymentAccess.SshConnection ssh = deployAccess.connect(host);
        int cols = initialCols > 0 ? initialCols : 120;
        int rows = initialRows > 0 ? initialRows : 30;
        String execCommand = String.format(
                "script -qec \"docker exec -it %s /bin/sh -c '%s'\" /dev/null",
                containerId, DEFAULT_SHELL_COMMAND.replace("\"", "\\\""));
        ChannelExec channel = ssh.session().createExecChannel(execCommand);
        channel.setPtyType("xterm");
        channel.setPtyColumns(cols);
        channel.setPtyLines(rows);
        channel.open().verify(10000, java.util.concurrent.TimeUnit.MILLISECONDS);
        return new OpenedExec(ssh, channel);
    }

    public void resize(PtyCapableChannelSession channel, int cols, int rows) throws IOException {
        if (channel == null || cols <= 0 || rows <= 0) {
            return;
        }
        channel.sendWindowChange(cols, rows);
    }

    /** SSH 连接 + 已打开的 exec 通道 */
    public record OpenedExec(DeploymentAccess.SshConnection ssh, ChannelExec channel) {
    }
}
