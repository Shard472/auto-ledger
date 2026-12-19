package com.dsh.autoledger;

/**
 * A03 通知监听断连重连策略（纯 Java，可桌面单测）。
 *
 * 每次断连最多 3 次请求，依次在断连后 2s、再过 10s、再过 30s 发出；
 * 只有“有授权、未连接、本 episode 未达上限”才允许请求；重连成功/撤权/关闭即停止。
 * 是否真正重连成功只以 onListenerConnected 为准（由 LedgerService 维护）。
 */
public final class RebindPolicy {

    private RebindPolicy() {
    }

    public static final long[] DELAYS_MS = {2000L, 10000L, 30000L};
    public static final int MAX_ATTEMPTS = 3;

    /**
     * 第 attemptNo 次（1..3）请求前应等待的毫秒数：1→2000，2→10000，3→30000。
     * 超出上限返回 -1（不再安排）。
     */
    public static long delayBeforeAttempt(int attemptNo) {
        if (attemptNo < 1 || attemptNo > MAX_ATTEMPTS) return -1L;
        return DELAYS_MS[attemptNo - 1];
    }

    /** 是否允许发出下一次 requestRebind：有授权、当前未连接、本 episode 未达上限。 */
    public static boolean canRequest(boolean authorized, int attemptsMade, boolean connected) {
        return authorized && !connected && attemptsMade >= 0 && attemptsMade < MAX_ATTEMPTS;
    }

    /** 已发出的请求数是否已用尽。 */
    public static boolean exhausted(int attemptsMade) {
        return attemptsMade >= MAX_ATTEMPTS;
    }
}
