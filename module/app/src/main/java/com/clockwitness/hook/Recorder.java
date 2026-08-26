package com.clockwitness.hook;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
import android.media.AudioManager;
import android.net.Uri;

import de.robv.android.xposed.XposedBridge;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 运行在时钟（com.android.deskclock）进程里的记录器。
 *
 * 把一次响铃组装成一个会话：
 *   登记登记(onScheduled) → 到点触发(onFire) → 开始响铃(onRingBegin)
 *   → 铃声实际播放结果(onAudioResult) → 结束原因(onCause/onTimeout)
 *   → 停止(onRingStopped / onServiceDestroyed) 时落盘并通知。
 *
 * 产物：
 *   1. logcat（Xposed 日志）
 *   2. 通过 ContentProvider 写入模块应用（模块应用可在 LSPosed 里被杀，不影响时钟进程记录）
 *   3. 用时钟应用自己的身份发一条"响铃报告"通知（时钟应用必然有通知权限）
 */
public final class Recorder {

    private static final String TAG = "[ClockWitness]";
    private static final Uri PROVIDER = Uri.parse("content://com.clockwitness.records/records");
    private static final String CHANNEL_ID = "clock_witness_ring";
    private static final int NOTIFY_ID_FALLBACK = 4711;

    /** 主存储：时钟应用自己的内部目录（任何系统限制都影响不到） */
    public static final String LOCAL_FILE = "clock_witness_records.jsonl";
    private static final long LOCAL_MAX_BYTES = 512L * 1024;

    private static final Object LOCK = new Object();
    /** 模块应用 provider 曾写入失败（包可见性/自启动限制）则不再反复尝试 */
    private static boolean sProviderBroken = false;

    private static class Session {
        AlarmInfo info;
        long fireAt;          // AlarmService.onStartCommand 收到触发指令
        long ringAt;          // AlarmKlaxon.start 真正开始响铃
        long endAt;
        int volume = -1;      // 闹钟流音量（开始响铃时的快照）
        String audio = "UNKNOWN";  // OK / FAIL / SILENT / UNKNOWN
        String cause;         // DISMISS / SNOOZE / TIMEOUT_* / TIMER_DISMISS / STOPPED ...
        boolean timeoutPending;
        boolean open = true;
    }

    private static Context sAppContext;
    private static Session sSession;
    /** 到点触发已收到、但尚未进入响铃流程的闹钟 */
    private static AlarmInfo sPendingFireInfo;
    private static long sPendingFireAt;

    private Recorder() {
    }

    public static void log(String msg) {
        XposedBridge.log(TAG + " " + msg);
    }

    /** 闹钟/计时器被登记进系统 AlarmManager（ActionAlarmClock） */
    public static void onScheduled(Context ctx, long triggerAt, String action, AlarmInfo info) {
        keep(ctx);
        String rec = "{\"v\":1,\"kind\":\"SCHEDULED\",\"ts\":" + System.currentTimeMillis()
                + ",\"triggerAt\":" + triggerAt
                + ",\"action\":" + Json.str(action)
                + ",\"alarm\":" + Json.alarm(info) + "}";
        deliver(rec, null, null, null);
    }

    /** AlarmService.onStartCommand 收到 ALARM_ALERT / TIMER_ALERT（before-hook，先于响铃链路） */
    public static void onFire(Context ctx, AlarmInfo info) {
        keep(ctx);
        synchronized (LOCK) {
            // 上一次"到点触发"始终没有进入响铃流程 → 记为"触发未响铃"
            if (sPendingFireInfo != null) {
                emitTriggerNoRingLocked();
            }
            if (sSession != null && sSession.open) {
                // Klaxon.start 先于本事件到达（onStartCommand 内部同步调用），
                // 属于同一次触发的迟到通知 → 并入当前会话，不要误判成被打断
                boolean sameEvent = sSession.fireAt == 0
                        && (info == null || sSession.info == null
                                || sSession.info.id == AlarmInfo.ID_BEDTIME
                                || sSession.info.id == info.id);
                if (sameEvent) {
                    sSession.fireAt = System.currentTimeMillis();
                    if (info != null && (sSession.info == null
                            || (sSession.info.hour < 0 && info.hour >= 0))) {
                        sSession.info = info;
                    }
                    log("fire merged into open ring session");
                    return;
                }
                closeLocked("PREEMPTED");
            }
            sPendingFireInfo = info;
            sPendingFireAt = System.currentTimeMillis();
            log("fire received: " + (info == null ? "?" : info.display()));
        }
    }

    /** AlarmKlaxon.start：真正开始响铃（含振动） */
    public static void onRingBegin(Context ctx, AlarmInfo info) {
        keep(ctx);
        synchronized (LOCK) {
            if (sSession != null && sSession.open) {
                closeLocked("PREEMPTED");
            }
            Session s = new Session();
            s.info = info;
            s.fireAt = sPendingFireAt;
            s.ringAt = System.currentTimeMillis();
            s.volume = alarmVolume(ctx);
            sSession = s;
            sPendingFireInfo = null;
            log("ring begin: " + (info == null ? "?" : info.display())
                    + " vol=" + s.volume);
        }
    }

    /** 各 PlaybackDelegate.play 的返回值：铃声是否真的放出来了 */
    public static void onAudioResult(Context ctx, boolean ok, int volume) {
        keep(ctx);
        synchronized (LOCK) {
            if (sSession == null || !sSession.open) {
                return;
            }
            if (volume >= 0) {
                sSession.volume = volume;
            } else if (sSession.volume < 0) {
                sSession.volume = alarmVolume(ctx);
            }
            sSession.audio = ok ? "OK" : "FAIL";
            log("audio result: " + sSession.audio + " vol=" + sSession.volume);
        }
    }

    /** 用户/系统主动结束：DISMISS / SNOOZE / TIMER_DISMISS */
    public static void onCause(String cause) {
        synchronized (LOCK) {
            if (sSession != null && sSession.open) {
                sSession.cause = sSession.timeoutPending ? ("TIMEOUT_" + cause) : cause;
                log("end cause: " + sSession.cause);
            }
        }
    }

    /** 超时自动停止（auto_silence），随后宿主会再调 snooze/dismiss，onCause 会细化 */
    public static void onTimeout() {
        synchronized (LOCK) {
            if (sSession != null && sSession.open) {
                sSession.timeoutPending = true;
                sSession.cause = "TIMEOUT";
                log("alert timeout");
            }
        }
    }

    /** AlarmKlaxon.stop（调用前 mAudioStarted==true 才算真实停止） */
    public static void onRingStopped() {
        synchronized (LOCK) {
            if (sSession == null || !sSession.open) {
                return;
            }
            closeLocked(null);
        }
    }

    /** AlarmService.onDestroy：兜底收尾 */
    public static void onServiceDestroyed() {
        synchronized (LOCK) {
            if (sSession != null && sSession.open) {
                closeLocked("SERVICE_STOPPED");
            }
            if (sPendingFireInfo != null) {
                emitTriggerNoRingLocked();
            }
        }
    }

    // ---------- 内部 ----------

    private static void closeLocked(String overrideCause) {
        Session s = sSession;
        s.open = false;
        s.endAt = System.currentTimeMillis();
        if (overrideCause != null && s.cause == null) {
            s.cause = overrideCause;
        }
        if (s.cause == null) {
            s.cause = "STOPPED";
        }
        if ("UNKNOWN".equals(s.audio)) {
            boolean silentish = s.info != null && (s.info.silent || s.info.alertUri == null);
            s.audio = silentish ? "SILENT" : "UNKNOWN";
        }
        emitRing(s);
        sSession = null;
    }

    private static void emitTriggerNoRingLocked() {
        long now = System.currentTimeMillis();
        String rec = "{\"v\":1,\"kind\":\"TRIGGER_NO_RING\",\"ts\":" + now
                + ",\"fireAt\":" + sPendingFireAt
                + ",\"alarm\":" + Json.alarm(sPendingFireInfo) + "}";
        String what = sPendingFireInfo == null ? "闹钟" : sPendingFireInfo.display();
        // 通知 ID 加偏移，避免覆盖同一闹钟的"已响铃"通知
        deliver(rec, sPendingFireInfo, "⚠️ 闹钟到点但未响铃",
                what + " 到点触发了，但始终没有进入响铃流程（可能被系统延迟、丢弃或判定过期）",
                100000);
        sPendingFireInfo = null;
    }

    private static void emitRing(Session s) {
        long durMs = Math.max(0, s.endAt - s.ringAt);
        long delayMs = (s.info != null && s.info.time > 0)
                ? Math.max(0, s.ringAt - s.info.time) : -1;

        StringBuilder b = new StringBuilder(256);
        b.append("{\"v\":1,\"kind\":\"RING\",\"ts\":").append(s.endAt);
        b.append(",\"fireAt\":").append(s.fireAt > 0 ? s.fireAt : -1);
        b.append(",\"ringAt\":").append(s.ringAt);
        b.append(",\"endAt\":").append(s.endAt);
        b.append(",\"durMs\":").append(durMs);
        b.append(",\"delayMs\":").append(delayMs);
        b.append(",\"vol\":").append(s.volume);
        b.append(",\"audio\":\"").append(s.audio).append('"');
        b.append(",\"cause\":\"").append(s.cause).append('"');
        b.append(",\"alarm\":").append(Json.alarm(s.info)).append('}');

        String title;
        if (s.info != null && s.info.isTimer()) {
            title = "⏱ 计时器响铃结束";
        } else {
            title = "✅ 闹钟已响铃 · " + (s.info == null ? "?" : s.info.displayTime());
        }
        StringBuilder t = new StringBuilder();
        if (s.info != null && s.info.label != null && !s.info.label.trim().isEmpty()) {
            t.append(s.info.label).append(" · ");
        }
        if (delayMs >= 0) {
            t.append("延迟 ").append(fmtMs(delayMs)).append(" · ");
        }
        t.append("响铃 ").append(fmtMs(durMs)).append(" · ").append(causeText(s.cause));
        if ("FAIL".equals(s.audio)) {
            t.append(" · ⚠️ 铃声播放失败（实际没响）");
        } else if ("SILENT".equals(s.audio)) {
            t.append(" · 🔇 静音闹钟（仅振动）");
        }
        if (s.volume == 0) {
            t.append(" · ⚠️ 闹钟音量为 0");
        }
        deliver(b.toString(), s.info, title, t.toString());
    }

    private static String causeText(String cause) {
        if (cause == null) {
            return "未知";
        }
        switch (cause) {
            case "DISMISS":
            case "TIMER_DISMISS":
                return "手动关闭";
            case "SNOOZE":
                return "稍后提醒";
            case "TIMEOUT_SNOOZE":
                return "超时后自动稍后提醒";
            case "TIMEOUT_DISMISS":
            case "TIMEOUT_TIMER_DISMISS":
                return "超时后自动关闭";
            case "TIMEOUT":
                return "超时结束";
            case "STOPPED":
            case "SERVICE_STOPPED":
                return "响铃被停止";
            case "PREEMPTED":
                return "被下一次响铃打断";
            default:
                return cause;
        }
    }

    private static String fmtMs(long ms) {
        long totalSec = ms / 1000;
        if (totalSec < 60) {
            return totalSec + "秒";
        }
        return (totalSec / 60) + "分" + (totalSec % 60) + "秒";
    }

    private static int alarmVolume(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            return am == null ? -1 : am.getStreamVolume(AudioManager.STREAM_ALARM);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ---------- 本地存储（时钟应用内部目录） ----------

    private static void appendLocal(Context ctx, String json) {
        try {
            File f = new File(ctx.getFilesDir(), LOCAL_FILE);
            if (f.length() > LOCAL_MAX_BYTES) {
                rotateLocal(f);
            }
            OutputStream os = new FileOutputStream(f, true);
            try {
                os.write(json.replace("\n", " ").replace("\r", " ")
                        .getBytes(StandardCharsets.UTF_8));
                os.write('\n');
            } finally {
                os.close();
            }
        } catch (Throwable t) {
            log("local append failed: " + t);
        }
    }

    private static void rotateLocal(File f) {
        try {
            byte[] all;
            InputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                all = bos.toByteArray();
            } finally {
                in.close();
            }
            int keep = all.length / 2;
            while (keep < all.length && all[keep] != '\n') {
                keep++;
            }
            if (keep < all.length) {
                keep++;
            }
            OutputStream os = new FileOutputStream(f);
            try {
                os.write(all, keep, all.length - keep);
            } finally {
                os.close();
            }
        } catch (IOException ignored) {
        }
    }

    private static void keep(Context ctx) {
        if (ctx != null) {
            sAppContext = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        }
    }

    private static void deliver(String rec, AlarmInfo info, String title, String text) {
        deliver(rec, info, title, text, 0);
    }

    private static void deliver(String rec, AlarmInfo info, String title, String text,
            int nidOffset) {
        log(rec);
        Context ctx = sAppContext;

        if (ctx == null) {
            return;
        }
        // 1) 主存储：写进时钟应用自己的内部目录，永远可用
        appendLocal(ctx, rec);
        // 2) 备份：同步一份到模块应用（可能被包可见性/自启动限制拦下，失败不重试）
        if (!sProviderBroken) {
            try {
                ContentValues cv = new ContentValues(1);
                cv.put("json", rec);
                ctx.getContentResolver().insert(PROVIDER, cv);
            } catch (Throwable t) {
                sProviderBroken = true;
                log("provider insert failed (will skip later): " + t);
            }
        }
        // 2) 响铃报告通知（用时钟应用的身份发出，它必然拥有闹钟通知权限）
        if (title == null) {
            return;
        }
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            // IMPORTANCE_LOW：静默通知，不与闹钟铃声抢存在感
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "闹钟响铃记录", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            Notification.Builder nb = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true);
            int nid = (info == null || info.id == AlarmInfo.ID_BEDTIME || info.id == AlarmInfo.ID_TIMER)
                    ? NOTIFY_ID_FALLBACK : Math.abs(info.id);
            nid += nidOffset;
            nm.notify(nid, nb.build());
        } catch (Throwable t) {
            log("notify failed: " + t);
        }
    }
}
