package com.example.carwithin;

final class InstrumentStatsText {
    private InstrumentStatsText() {}

    /** EasyConn 主界面第三行。钱江拉帧模式入队即返回，入队数与实际写给仪表的帧数分开显示。 */
    static String easyConn(boolean qianjiang, long queued, long sentToInstrument) {
        return qianjiang
            ? "已编码入队 " + queued + " 帧 · 已发给仪表 " + sentToInstrument + " 帧"
            : "仪表已请求 " + queued + " 帧";
    }
}
