package com.gameplatform.websocket;

import com.gameplatform.deploy.DeploymentAccess;
import lombok.extern.slf4j.Slf4j;

/**
 * PTY 会话 + 它所在的 SSH 连接：一条被注册进 {@link ConnectionLifecycle} 的可关闭资源。
 *
 * <p>{@link PtySession} 只拥有通道，SSH 会话由建连方（{@code DeploymentAccess}）拥有。
 * 关闭顺序固定：先停 PTY 的读取线程与通道，再释放 SSH 连接。
 * 这条顺序原来在 ssh / docker-exec / 实例控制台三处各写一遍，现在只有这一份。
 */
@Slf4j
public record PtySessionHandle(PtySession pty, DeploymentAccess.SshConnection ssh, String label)
        implements AutoCloseable {

    @Override
    public void close() {
        pty.close();
        ssh.close();
        log.info("{} 会话已关闭", label);
    }
}
