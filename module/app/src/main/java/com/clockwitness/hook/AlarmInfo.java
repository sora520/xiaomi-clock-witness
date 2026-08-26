package com.clockwitness.hook;

import de.robv.android.xposed.XposedHelpers;

/**
 * 宿主 com.android.deskclock.Alarm 对象的只读快照。
 * 只在 hook 线程里取值，跨线程只传递本对象，避免持有宿主实例。
 */
public final class AlarmInfo {

    /** 宿主用 id == -2 表示计时器 */
    public static final int ID_TIMER = -2;
    public static final int ID_BEDTIME = Integer.MIN_VALUE;

    public int id = ID_BEDTIME;
    /** 计划触发时刻（epoch ms），由宿主在登记时写入 */
    public long time;
    public int hour = -1;
    public int minutes = -1;
    public String label;
    public boolean vibrate;
    public boolean silent;
    /** 0=普通闹钟 2=班次闹钟 */
    public int type;
    public String alertUri;

    public boolean isTimer() {
        return id == ID_TIMER;
    }

    public String displayTime() {
        if (hour < 0 || minutes < 0) {
            return "?";
        }
        return String.format(java.util.Locale.US, "%02d:%02d", hour, minutes);
    }

    /** 人类可读的一行描述，例如 "07:00 · 上班" */
    public String display() {
        if (isTimer()) {
            return "计时器" + (isEmpty(label) ? "" : " · " + label);
        }
        String s = displayTime();
        if (!isEmpty(label)) {
            s += " · " + label;
        }
        return s;
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static AlarmInfo of(Object alarm) {
        AlarmInfo a = new AlarmInfo();
        if (alarm == null) {
            return a;
        }
        a.id = getInt(alarm, "id", ID_BEDTIME);
        a.time = getLong(alarm, "time", 0L);
        a.hour = getInt(alarm, "hour", -1);
        a.minutes = getInt(alarm, "minutes", -1);
        a.label = getStr(alarm, "label");
        a.vibrate = getBool(alarm, "vibrate", false);
        a.silent = getBool(alarm, "silent", false);
        a.type = getInt(alarm, "type", 0);
        Object uri = getObject(alarm, "alert");
        a.alertUri = uri == null ? null : String.valueOf(uri);
        return a;
    }

    private static int getInt(Object o, String f, int d) {
        try {
            return XposedHelpers.getIntField(o, f);
        } catch (Throwable t) {
            return d;
        }
    }

    private static long getLong(Object o, String f, long d) {
        try {
            Object v = XposedHelpers.getObjectField(o, f);
            return v instanceof Long ? (Long) v : d;
        } catch (Throwable t) {
            return d;
        }
    }

    private static boolean getBool(Object o, String f, boolean d) {
        try {
            return XposedHelpers.getBooleanField(o, f);
        } catch (Throwable t) {
            return d;
        }
    }

    private static String getStr(Object o, String f) {
        try {
            Object v = XposedHelpers.getObjectField(o, f);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object getObject(Object o, String f) {
        try {
            return XposedHelpers.getObjectField(o, f);
        } catch (Throwable t) {
            return null;
        }
    }
}
