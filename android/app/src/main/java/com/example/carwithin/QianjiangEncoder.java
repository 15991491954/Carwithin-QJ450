package com.example.carwithin;

/**
 * 钱江仪表 H.264 编码参数，对齐官方 EasyConn App 的实测行为。
 *
 * 依据：官方 verbose 日志 2026-12-10 22:06，仪表 0x10 请求
 * deviceWidth=800, deviceHeight=352, wantFps=0, wantEncoder=2, bitRate=4194304,
 * capScreenMode=0, supportExtendProtocol=0；编码器输入为
 * 800x352, bitrate=4194304, frame-rate=36.0, i-frame-interval=3, color-format=21，
 * 未设置 profile/level（编码器默认输出 High / Level 3.0），bitrate-mode=1(VBR)。
 *
 * 这里只放可直接单元测试的决策；MediaFormat 的具体键仍在 MirrorSession 中设置。
 */
final class QianjiangEncoder {
    /** 官方 i-frame-interval = 3 秒。 */
    static final int I_FRAME_INTERVAL_SECONDS = 3;
    /** 官方 getBitRate()：仪表下发 0 时回落 3,000,000。 */
    static final int FALLBACK_BITRATE = 3_000_000;
    /** 官方不设置 KEY_PROFILE/KEY_LEVEL，交给编码器默认值。 */
    static final boolean SETS_EXPLICIT_PROFILE = false;
    /** 官方 SDK 不主动请求同步帧，关键帧只由 i-frame-interval 决定。 */
    static final boolean REQUESTS_PERIODIC_SYNC = false;

    private QianjiangEncoder() {}

    static int bitrate(int requested) {
        return requested != 0 ? requested : FALLBACK_BITRATE;
    }
}
