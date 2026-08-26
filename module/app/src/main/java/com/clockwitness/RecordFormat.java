package com.clockwitness;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 单条 JSONL 记录的结构化解析与文本格式化。时钟内嵌页面与导出共用。 */
public final class RecordFormat {

    private static final SimpleDateFormat TS =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
    private static final SimpleDateFormat TTS =
            new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());

    /** 一条记录的结构化视图 */
    public static class Rec {
        public String icon;
        public String when;
        public String title;
        public String detail;
        public String warn;
        public boolean alert;
    }

    private RecordFormat() {
    }

    public static Rec parse(String json) {
        Rec r = new Rec();
        String kind = s(json, "kind");
        long ts = n(json, "ts");
        r.when = ts > 0 ? TS.format(new Date(ts)) : "?";
        String alarm = alarmBrief(json);

        if ("SCHEDULED".equals(kind)) {
            long triggerAt = n(json, "triggerAt");
            r.icon = "📜";
            r.title = alarm;
            r.detail = "已登记，计划 "
                    + (triggerAt > 0 ? TTS.format(new Date(triggerAt)) : "?") + " 响铃";
        } else if ("TRIGGER_NO_RING".equals(kind)) {
            r.icon = "⚠️";
            r.title = alarm;
            r.detail = "到点触发了，但没进入响铃流程（检查省电/后台限制）";
            r.alert = true;
        } else if ("RING".equals(kind)) {
            long dur = n(json, "durMs");
            long delay = n(json, "delayMs");
            String audio = s(json, "audio");
            String cause = s(json, "cause");
            long vol = n(json, "vol");
            r.icon = ("FAIL".equals(audio) || vol == 0) ? "❌"
                    : ("SILENT".equals(audio) ? "🔇" : "✅");
            r.title = alarm;
            StringBuilder d = new StringBuilder();
            if (delay >= 0) {
                d.append("延迟").append(humanMs(delay)).append(" · ");
            }
            d.append("响了").append(humanMs(dur)).append(" · ").append(causeText(cause));
            d.append(" · 音量").append(vol < 0 ? "?" : vol);
            r.detail = d.toString();
            if ("FAIL".equals(audio)) {
                r.warn = "铃声播放失败（实际没响）";
                r.alert = true;
            } else if (vol == 0) {
                r.warn = "闹钟音量为 0，等于没响";
                r.alert = true;
            } else if ("SILENT".equals(audio)) {
                r.warn = "静音闹钟（仅振动）";
            }
        } else {
            r.icon = "·";
            r.title = kind == null || kind.isEmpty() ? "记录" : kind;
            r.detail = json;
        }
        return r;
    }

    /** 等宽纯文本版（导出/分享用） */
    public static String format(String json) {
        Rec r = parse(json);
        StringBuilder sb = new StringBuilder(r.icon).append(' ').append(r.when)
                .append(" · ").append(r.title);
        if (r.detail != null && !r.detail.isEmpty()) {
            sb.append("\n    ").append(r.detail);
        }
        if (r.warn != null && !r.warn.isEmpty()) {
            sb.append("\n    ⚠️ ").append(r.warn);
        }
        return sb.toString();
    }

    private static String alarmBrief(String json) {
        Matcher m = Pattern.compile(
                "\"alarm\":\\{\"id\":(-?\\d+),\"time\":(-?\\d+),\"hour\":(-?\\d+),"
                        + "\"minutes\":(-?\\d+),\"label\":(\".*?\"|null)").matcher(json);
        if (!m.find()) {
            return "未知闹钟";
        }
        int id = Integer.parseInt(m.group(1));
        int hour = Integer.parseInt(m.group(3));
        int minutes = Integer.parseInt(m.group(4));
        String raw = m.group(5);
        String label = "null".equals(raw) ? "" : raw.substring(1, raw.length() - 1)
                .replace("\\\"", "\"").replace("\\\\", "\\");
        if (id == -2) {
            return "计时器" + (label.isEmpty() ? "" : " · " + label);
        }
        return String.format(Locale.US, "%02d:%02d", hour, minutes)
                + (label.isEmpty() ? "" : " · " + label);
    }

    private static String s(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static long n(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":(-?\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : Long.MIN_VALUE;
    }

    private static String causeText(String cause) {
        switch (cause == null ? "" : cause) {
            case "DISMISS":
            case "TIMER_DISMISS":
                return "手动关闭";
            case "SNOOZE":
                return "稍后提醒";
            case "TIMEOUT_SNOOZE":
                return "超时自动稍后提醒";
            case "TIMEOUT_DISMISS":
            case "TIMEOUT_TIMER_DISMISS":
                return "超时自动关闭";
            case "TIMEOUT":
                return "超时结束";
            case "STOPPED":
            case "SERVICE_STOPPED":
                return "被停止";
            case "PREEMPTED":
                return "被打断";
            default:
                return cause == null || cause.isEmpty() ? "未知" : cause;
        }
    }

    private static String humanMs(long ms) {
        long totalSec = ms / 1000;
        if (totalSec < 60) {
            return totalSec + "秒";
        }
        return (totalSec / 60) + "分" + (totalSec % 60) + "秒";
    }
}
