package com.gameplatform.websocket;

import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.PtyCapableChannelSession;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * docker exec 交互终端连接器（共享组件）。
 *
 * <p>统一「SSH 建连 + docker exec 交互通道」逻辑，供
 * {@link DockerExecWebSocketHandler}（docker exec 终端页）与
 * {@link InstanceConsoleWebSocketHandler}（实例控制台 docker 分支）复用，
 * 避免两处各写一套 pty/TERM 配置。
 *
 * <p>与宿主机 Web 终端一致使用 SSH shell 通道，让 {@code docker exec -it}
 * 直接继承同一个 PTY。窗口 resize 会作用于该 PTY，并传递给容器内 shell。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DockerExecConnector {

    private static final String DEFAULT_SHELL_COMMAND =
            "env TERM=xterm-256color ${SHELL:-/bin/sh} -i";
    private static final String CLEAR_SCREEN_SEQUENCE = "\\033[2J\\033[3J\\033[H";

    private final DeploymentAccess deployAccess;

    public OpenedExec openInteractive(Host host, String containerId) throws Exception {
        return openInteractive(host, containerId, 120, 30);
    }

    /**
     * 建立 SSH 连接并打开交互 shell，再通过 {@code exec docker exec -it}
     * 将同一个 PTY 交给容器内 shell。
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
        String dockerCommand = String.format(
                "docker exec -it %s /bin/sh -c '%s'",
                containerId, DEFAULT_SHELL_COMMAND.replace("\"", "\\\""));
        ChannelShell channel = ssh.session().createShellChannel();
        channel.setPtyType("xterm-256color");
        channel.setPtyColumns(cols);
        channel.setPtyLines(rows);
        channel.open().verify(10000, TimeUnit.MILLISECONDS);
        channel.getInvertedIn().write(
                ("stty -echo; printf '" + CLEAR_SCREEN_SEQUENCE + "'; exec "
                        + dockerCommand + "\r").getBytes(StandardCharsets.UTF_8));
        channel.getInvertedIn().flush();
        return new OpenedExec(ssh, channel);
    }

    public void resize(PtyCapableChannelSession channel, int cols, int rows) throws IOException {
        if (channel == null || cols <= 0 || rows <= 0) {
            return;
        }
        channel.sendWindowChange(cols, rows);
    }

    /** SSH 连接 + 已打开的 shell 通道 */
    public record OpenedExec(DeploymentAccess.SshConnection ssh, ChannelShell channel) {
    }
}
