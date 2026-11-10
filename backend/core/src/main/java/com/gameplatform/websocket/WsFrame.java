package com.gameplatform.websocket;

/**
 * WebSocket 文本帧契约（唯一一份）。
 *
 * <p>改造前六个 handler 各自声明一个内部类 {@code WsMessage}，字段、构造器、
 * JSON 形状逐字相同，却互相不可见——于是协议事实上存在六份"方言"：
 * 有的用 {@code {type,data}}，有的用 {@code {type,cols,rows}}，心跳既可能是裸文本
 * {@code "ping"} 也可能是 {@code {type:"ping"}}，全凭每个 handler 自己特判。
 *
 * <p>本 record 是这条协议的唯一声明处：一个帧要么携带 {@code data}（文本载荷），
 * 要么携带 {@code cols}/{@code rows}（PTY 尺寸），允许两者皆空（心跳、连接确认）。
 *
 * @param type 帧类型：{@code connected} / {@code output} / {@code error} / {@code info}
 *             / {@code pong} / {@code status}；入站另有 {@code command} / {@code input}
 *             / {@code resize} / {@code ping} / {@code lines} / {@code pause}
 * @param data 文本载荷（输出内容、命令、错误文案等）
 * @param cols PTY 列数（仅 {@code resize} 帧）
 * @param rows PTY 行数（仅 {@code resize} 帧）
 */
public record WsFrame(String type, String data, Integer cols, Integer rows) {

    /** 心跳请求（裸文本形式，兼容既有前端）。 */
    public static final String PING_TYPE = "ping";
    /** 心跳应答。 */
    public static final String PONG_TYPE = "pong";

    public static WsFrame of(String type, String data) {
        return new WsFrame(type, data, null, null);
    }

    public static WsFrame output(String data) {
        return new WsFrame("output", data, null, null);
    }

    public static WsFrame error(String message) {
        return new WsFrame("error", message, null, null);
    }

    public static WsFrame info(String message) {
        return new WsFrame("info", message, null, null);
    }

    public static WsFrame connected(String message) {
        return new WsFrame("connected", message, null, null);
    }

    public static WsFrame status(String value) {
        return new WsFrame("status", value, null, null);
    }

    public static WsFrame pong() {
        return new WsFrame(PONG_TYPE, "", null, null);
    }

    public static WsFrame resize(int cols, int rows) {
        return new WsFrame("resize", null, cols, rows);
    }

    /** 是否为心跳（无论裸文本还是 JSON 形式，解析后都归一到这里）。 */
    public boolean isPing() {
        return PING_TYPE.equals(type);
    }
}
