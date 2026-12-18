package com.tvtraffic.overlay;

import android.net.TrafficStats;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

/**
 * 优先直接读取内核 /proc/net/dev 汇总物理上网网卡（Wi-Fi、有线、USB 网卡）的累计流量，
 * 避免部分定制 ROM 中 NetworkStatsService / TrafficStats 异常导致始终显示 0，
 * 同时排除 lo / tun / tap 等虚拟接口防止开启 VPN 时速率翻倍。
 * 若 /proc/net/dev 不可读或未匹配到网卡，则自动回退到 TrafficStats。
 */
public final class TrafficSampler {

    private static final String PROC_NET_DEV = "/proc/net/dev";

    private long lastRx = -1L;
    private long lastTx = -1L;
    private long lastTs = 0L;

    /** 重置基准，切换网络或服务重启后调用，避免出现一次巨大的瞬时值 */
    public void reset() {
        long[] totals = readTotalBytes();
        lastRx = totals[0];
        lastTx = totals[1];
        lastTs = System.currentTimeMillis();
    }

    /**
     * @return long[]{rxBytesPerSec, txBytesPerSec}，取不到时返回 {-1,-1}
     */
    public long[] sample() {
        long now = System.currentTimeMillis();
        long[] totals = readTotalBytes();
        long rx = totals[0];
        long tx = totals[1];

        if (rx == TrafficStats.UNSUPPORTED || tx == TrafficStats.UNSUPPORTED) {
            return new long[]{-1L, -1L};
        }

        if (lastRx < 0 || lastTs == 0) {
            lastRx = rx;
            lastTx = tx;
            lastTs = now;
            return new long[]{0L, 0L};
        }

        long dt = now - lastTs;
        if (dt <= 0) return new long[]{0L, 0L};

        long drx = rx - lastRx;
        long dtx = tx - lastTx;
        // 计数回绕或网络重置，丢弃本次
        if (drx < 0 || dtx < 0) {
            lastRx = rx;
            lastTx = tx;
            lastTs = now;
            return new long[]{0L, 0L};
        }

        lastRx = rx;
        lastTx = tx;
        lastTs = now;

        long rxRate = drx * 1000L / dt;
        long txRate = dtx * 1000L / dt;
        return new long[]{rxRate, txRate};
    }

    private static long[] readTotalBytes() {
        long[] procTotals = readProcNetDev();
        if (procTotals != null) {
            return procTotals;
        }
        return new long[]{
                TrafficStats.getTotalRxBytes(),
                TrafficStats.getTotalTxBytes()
        };
    }

    private static long[] readProcNetDev() {
        long totalRx = 0L;
        long totalTx = 0L;
        int matched = 0;

        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader(PROC_NET_DEV), 2048);
            String line;
            while ((line = reader.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;

                String iface = line.substring(0, colon).trim();
                if (!isTrackedInterface(iface)) continue;

                String rest = line.substring(colon + 1).trim();
                if (rest.isEmpty()) continue;

                String[] cols = rest.split("\\s+");
                if (cols.length < 9) continue;

                try {
                    long rx = Long.parseLong(cols[0]);
                    long tx = Long.parseLong(cols[8]);
                    if (rx >= 0 && tx >= 0) {
                        totalRx += rx;
                        totalTx += tx;
                        matched++;
                    }
                } catch (NumberFormatException ignored) {
                    // 跳过异常行
                }
            }
        } catch (IOException ignored) {
            return null;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
            }
        }

        if (matched == 0) {
            return null;
        }
        return new long[]{totalRx, totalTx};
    }

    private static boolean isTrackedInterface(String iface) {
        return iface.startsWith("wlan")
                || iface.startsWith("eth")
                || iface.startsWith("enp")
                || iface.startsWith("eno")
                || iface.startsWith("ens")
                || iface.startsWith("usb")
                || iface.startsWith("rndis")
                || iface.startsWith("rmnet_data");
    }
}
