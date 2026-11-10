package com.gameplatform.websocket;

import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.PtyCapableChannelSession;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一条 PTY 会话的完整生命周期——**全仓库唯一实现**。
 *
 * <p>改造前这段约 150 行的职责（开通道、起 {@code is.available()>0} 轮询读取线程、
 * 在 {@code synchronized(session)} 下串行推 TextMessage、拆通道）被四个私有会话类
 * 各抄一遍：{@code SshConnection}、{@code DockerExecSession}、{@code ConsoleConnection}
 * （以及已删除的 attach 会话）。副本之间已经出现了不是意图、而是 bug 的分歧：
 * <ul>
 *   <li>{@code SshConnection.sendMessage} 是唯一不加锁的，而它的读取线程也在并发写
 *       （Tomcat 并发 {@code sendMessage} 会抛 {@code TEXT_PARTIAL_WRITING}）</li>
 *   <li>{@code DockerExecSession} 没有 {@code input} 分支</li>
 *   <li>只有 {@code ConsoleConnection} 会把读取异常翻成前端可见的 error 帧</li>
 * </ul>
 *
 * <p>本类把三条不变量收敛为一份实现：
 * <ol>
 *   <li><b>至多一个写出者</b>：所有帧经 {@link #send} 走同一把 session 锁</li>
 *   <li><b>读取循环只有一份</b>：stdout + stderr 同线程轮询，退出条件统一</li>
 *   <li><b>关闭顺序固定</b>：停止标志 → 取消读取线程 → 关通道 → 关 SSH → 注销</li>
 * </ol>
 *
 * <p>传输差异（ssh shell / docker exec -it）不在本类内：调用方用
 * {@link DockerExecConnector} 或自建 {@code ChannelShell} 打开通道后交给这里，
 * 「怎么开」是启动策略，「开好之后怎么跑」才是本类的职责。
 */
@Slf4j
public class PtySession implements AutoCloseable {

    /** 轮询间隔：MINA 的 available() 不是阻塞语义，只能小步轮询。 */
    private static final long POLL_INTERVAL_MS = 10L;

    private static final int BUFFER_SIZE = 1024;

    private final PtyCapableChannelSession channel;
    private final java.util.function.Consumer<WsFrame> frameSink;
    private final ExecutorService executor;
    private final AtomicBoolean connected = new AtomicBoolean(true);

    private Future<?> outputReader;

    /**
     * @param channel   已打开的 PTY 通道（ChannelShell 或其他 PtyCapableChannelSession）
     * @param frameSink 出站帧的接收方（由 handler 注入，通常是 {@code frame -> send(session, frame)}）；
     *                  序列化与 session 锁住在那唯一一处，本类不重复实现
     * @param executor  共享 IO 线程池（来自 {@link ConnectionLifecycle#executor()}）
     */
    public PtySession(PtyCapableChannelSession channel,
                      java.util.function.Consumer<WsFrame> frameSink,
                      ExecutorService executor) {
        this.channel = channel;
        this.frameSink = frameSink;
        this.executor = executor;
        startOutputReader();
    }

    // ==================== 写入 ====================

    /**
     * 写入原始字节（终端按键、命令）。
     *
     * @throws IOException 连接已关闭
     */
    public void write(String text) throws IOException {
        if (!connected.get()) {
            throw new IOException("连接已关闭");
        }
        OutputStream os = channel.getInvertedIn();
        os.write(text.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    /**
     * 调整 PTY 尺寸。
     *
     * <p>只有这一条实现：MINA 的 {@link PtyCapableChannelSession#sendWindowChange} 是可行的，
     * 旧 {@code SshConnection.resizeTerminal} 声称"MINA 不支持"是错的（同包的容器路径早已做成）。
     *
     * @return 是否实际下发（尺寸非法或已关闭时返回 false）
     */
    public boolean resize(int cols, int rows) {
        if (!connected.get() || cols <= 0 || rows <= 0) {
            return false;
        }
        try {
            channel.sendWindowChange(cols, rows);
            log.debug("调整终端大小: cols={}, rows={}", cols, rows);
            return true;
        } catch (IOException e) {
            log.warn("调整终端大小失败: cols={}, rows={}, reason={}", cols, rows, e.getMessage());
            return false;
        }
    }

    // ==================== 帧写出（唯一） ====================

    /**
     * 把一帧交给 handler 的发送出口（序列化与 session 锁只有一份，在
     * {@link AbstractWebSocketHandler#send} 里）。
     */
    public void send(WsFrame frame) {
        if (frame == null || frameSink == null) {
            return;
        }
        frameSink.accept(frame);
    }

    public void sendOutput(String data) {
        send(WsFrame.output(data));
    }

    public void sendError(String message) {
        send(WsFrame.error(message));
    }

    public boolean isConnected() {
        return connected.get() && channel.isOpen();
    }

    // ==================== 读取循环（唯一） ====================

    private void startOutputReader() {
        outputReader = executor.submit(() -> {
            try (InputStream out = channel.getInvertedOut();
                 InputStream err = channel.getInvertedErr()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                while (connected.get()) {
                    boolean readAny = drain(out, buffer);
                    readAny |= drain(err, buffer);
                    if (!readAny) {
                        Thread.sleep(POLL_INTERVAL_MS);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                if (connected.get()) {
                    log.error("读取 PTY 输出失败: {}", e.getMessage());
                    // 只有这一处把读取失败翻成前端可见的错误（改造前仅容器控制台这么做）
                    sendError("连接已断开");
                }
            }
        });
    }

    /** @return 本次是否读到数据（读到就不 sleep，避免高频输出时被轮询间隔拖慢） */
    private boolean drain(InputStream stream, byte[] buffer) throws IOException {
        if (stream == null || stream.available() <= 0) {
            return false;
        }
        int len = stream.read(buffer);
        if (len <= 0) {
            return false;
        }
        sendOutput(new String(buffer, 0, len, StandardCharsets.UTF_8));
        return true;
    }

    // ==================== 关闭（顺序固定） ====================

    @Override
    public void close() {
        if (!connected.compareAndSet(true, false)) {
            return; // 幂等：重复关闭直接返回
        }

        if (outputReader != null) {
            outputReader.cancel(true);
        }
        try {
            channel.close();
        } catch (Exception e) {
            log.debug("关闭 PTY 通道失败: {}", e.getMessage());
        }
        log.debug("PTY 会话已关闭");
    }

    /** 关闭顺序里"关 SSH 连接"那一步由持有者负责（PtySession 不拥有 SSH 会话）。 */
}
