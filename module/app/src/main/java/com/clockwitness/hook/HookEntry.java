package com.clockwitness.hook;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * 小米时钟（com.android.deskclock 18.x / HyperOS）闹钟响铃记录。
 *
 * 依据 18.17.0 反编译结果确认的链路：
 *   登记链路  AlarmUtils.setServiceAlarm(ctx, at, intent) → AlarmManager.setAlarmClock(...)
 *   触发链路  AlarmService.onStartCommand(ALARM_ALERT/TIMER_ALERT)
 *   响铃链路  AlarmKlaxon.start(ctx, alarm) → AsyncRingtonePlayer → xxPlaybackDelegate.play()
 *   结束链路  AlarmHelper.snoozeAlarm / dismissAlarm / dismissTimer
 *             AlarmService.handleAlertTimeout（超时）→ AlarmKlaxon.stop → AlarmService.onDestroy
 */
public class HookEntry implements IXposedHookLoadPackage {

    private static final String CLOCK_PKG = "com.android.deskclock";
    private static final String ACTION_ALARM_ALERT = "com.android.deskclock.ALARM_ALERT";
    private static final String ACTION_TIMER_ALERT = "com.android.deskclock.TIMER_ALERT";

    private static final String C_ALARM = "com.android.deskclock.Alarm";
    private static final String C_ALARM_UTILS = "com.android.deskclock.util.AlarmUtils";
    private static final String C_ALARM_HELPER = "com.android.deskclock.util.AlarmHelper";
    private static final String C_ALARM_SERVICE = "com.android.deskclock.alarm.alert.AlarmService";
    private static final String C_ALARM_KLAXON = "com.android.deskclock.alarm.alert.AlarmKlaxon";
    private static final String C_DEFAULT_DELEGATE =
            "com.android.deskclock.alarm.alert.DefaultPlaybackDelegate";
    private static final String C_WEATHER_DELEGATE =
            "com.android.deskclock.alarm.alert.WeatherPlaybackDelegate";
    private static final String C_XIAOAI_DELEGATE =
            "com.android.deskclock.alarm.alert.XiaiAiPlaybackDelegate";
    private static final String C_TIMER_DELEGATE =
            "com.android.deskclock.timer.TimerPlaybackDelegate";

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!CLOCK_PKG.equals(lpparam.packageName)) {
            return;
        }
        final ClassLoader cl = lpparam.classLoader;
        final Class<?> cAlarm = XposedHelpers.findClass(C_ALARM, cl);
        Recorder.log("loaded in " + lpparam.packageName + " (" + lpparam.processName + ")");

        // ---- 登记闹钟/计时器（写进系统 AlarmManager 的时刻） ----
        safe("AlarmUtils.setServiceAlarm", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_UTILS, cl);
                XposedHelpers.findAndHookMethod(c, "setServiceAlarm",
                        Context.class, long.class, Intent.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                long triggerAt = (Long) param.args[1];
                                Intent intent = (Intent) param.args[2];
                                String action = intent == null ? null : intent.getAction();
                                // 只有真正"到点响铃"的登记才记录（排除到达通知等杂项广播）
                                if (!ACTION_ALARM_ALERT.equals(action)
                                        && !ACTION_TIMER_ALERT.equals(action)) {
                                    return;
                                }
                                Recorder.onScheduled((Context) param.args[0], triggerAt, action,
                                        AlarmInfo.of(parseAlarm(cl, intent)));
                            }
                        });
            }
        });

        // ---- 到点触发：AlarmService 收到响铃指令 ----
        safe("AlarmService.onStartCommand", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_SERVICE, cl);
                XposedHelpers.findAndHookMethod(c, "onStartCommand",
                        Intent.class, int.class, int.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Intent intent = (Intent) param.args[0];
                                if (intent == null) {
                                    return;
                                }
                                String action = intent.getAction();
                                if (!ACTION_ALARM_ALERT.equals(action)
                                        && !ACTION_TIMER_ALERT.equals(action)) {
                                    return;
                                }
                                Recorder.onFire((Context) param.thisObject,
                                        AlarmInfo.of(parseAlarm(cl, intent)));
                            }
                        });
            }
        });

        // ---- 真正开始响铃 ----
        safe("AlarmKlaxon.start", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_KLAXON, cl);
                XposedHelpers.findAndHookMethod(c, "start",
                        Context.class, cAlarm, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                Recorder.onRingBegin((Context) param.args[0],
                                        AlarmInfo.of(param.args[1]));
                            }
                        });
            }
        });

        // ---- 停止响铃（仅当确实在响，mAudioStarted==true） ----
        safe("AlarmKlaxon.stop", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_KLAXON, cl);
                XposedHelpers.findAndHookMethod(c, "stop", Context.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!XposedHelpers.getBooleanField(param.thisObject, "mAudioStarted")) {
                                return;
                            }
                        } catch (Throwable ignored) {
                        }
                        Recorder.onRingStopped();
                    }
                });
            }
        });

        // ---- 响铃服务销毁（兜底收尾，也能抓到"触发了但没响"） ----
        safe("AlarmService.onDestroy", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_SERVICE, cl);
                XposedHelpers.findAndHookMethod(c, "onDestroy", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Recorder.onServiceDestroyed();
                    }
                });
            }
        });

        // ---- 超时自动停止（auto_silence，默认 10 分钟） ----
        safe("AlarmService.handleAlertTimeout", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_SERVICE, cl);
                XposedHelpers.findAndHookMethod(c, "handleAlertTimeout", cAlarm,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Recorder.onTimeout();
                            }
                        });
            }
        });

        // ---- 主动结束：稍后提醒 / 关闭 / 计时器关闭 ----
        safe("AlarmHelper.snoozeAlarm", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_HELPER, cl);
                XposedHelpers.findAndHookMethod(c, "snoozeAlarm",
                        Context.class, cAlarm, int.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Recorder.onCause("SNOOZE");
                            }
                        });
            }
        });
        safe("AlarmHelper.dismissAlarm", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_HELPER, cl);
                XposedHelpers.findAndHookMethod(c, "dismissAlarm",
                        Context.class, cAlarm, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Recorder.onCause("DISMISS");
                            }
                        });
            }
        });
        safe("AlarmHelper.dismissTimer", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(C_ALARM_HELPER, cl);
                XposedHelpers.findAndHookMethod(c, "dismissTimer",
                        Context.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Recorder.onCause("TIMER_DISMISS");
                            }
                        });
            }
        });

        // ---- 铃声实际播放结果（四种 PlaybackDelegate.play 都返回 boolean） ----
        hookDelegate(cl, C_DEFAULT_DELEGATE, true);
        hookDelegate(cl, C_WEATHER_DELEGATE, false);
        hookDelegate(cl, C_XIAOAI_DELEGATE, false);
        hookDelegate(cl, C_TIMER_DELEGATE, false);

        // ---- 在时钟的「闹钟设置」页里注入「闹钟响铃记录」入口 ----
        hookSettingsEntry(cl);

        // ---- 历史页载体：复用 SettingsActivity（原生主题/状态栏/侧滑转场动画） ----
        hookHistoryPage(cl);
    }

    /** 启动时钟自己的 SettingsActivity，由 hookHistoryPage 接管内容区 */
    private void hookHistoryPage(final ClassLoader cl) {
        safe("SettingsActivity.onCreate", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(
                        "com.android.deskclock.settings.SettingsActivity", cl);
                XposedHelpers.findAndHookMethod(c, "onCreate", Bundle.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Activity activity = (Activity) param.thisObject;
                                    Intent intent = activity.getIntent();
                                    if (intent != null && intent.getBooleanExtra(
                                            HistoryUi.EXTRA_SHOW, false)) {
                                        HistoryUi.attach(activity);
                                    }
                                } catch (Throwable t) {
                                    Recorder.log("attach history page failed: " + t);
                                }
                            }
                        });
            }
        });
    }

    /**
     * 时钟 app 内的查看入口：往 AlarmSettingsFragment（androidx/miuix preference）
     * 的设置列表末尾加一项，点击打开模块的历史页面。
     */
    private void hookSettingsEntry(final ClassLoader cl) {
        safe("AlarmSettingsFragment.onCreatePreferences", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> cFrag = XposedHelpers.findClass(
                        "com.android.deskclock.settings.AlarmSettingsFragment", cl);
                Class<?> cListener = XposedHelpers.findClass(
                        "androidx.preference.Preference$OnPreferenceClickListener", cl);
                // 优先 miuix 样式，找不到再退回 androidx
                Class<?> cPref;
                try {
                    cPref = XposedHelpers.findClass("miuix.preference.BasePreference", cl);
                } catch (Throwable t) {
                    cPref = XposedHelpers.findClass("androidx.preference.Preference", cl);
                }
                final Class<?> prefClass = cPref;
                final Object listener = Proxy.newProxyInstance(cl, new Class[]{cListener},
                        new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method m, Object[] args) {
                                if ("onPreferenceClick".equals(m.getName()) && args != null
                                        && args.length > 0 && args[0] != null) {
                                    try {
                                        Context pctx = (Context)
                                                XposedHelpers.callMethod(args[0], "getContext");
                                        // 打开时钟内的历史页（原生转场动画）
                                        HistoryUi.start(pctx);
                                    } catch (Throwable t) {
                                        Recorder.log("show history failed: " + t);
                                    }
                                }
                                return Boolean.TRUE;
                            }
                        });
                XposedHelpers.findAndHookMethod(cFrag, "onCreatePreferences",
                        Bundle.class, String.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object fragment = param.thisObject;
                                    Object screen = XposedHelpers.callMethod(fragment,
                                            "getPreferenceScreen");
                                    if (screen == null) {
                                        return;
                                    }
                                    // 页面重建时避免重复添加
                                    Object exist = XposedHelpers.callMethod(fragment,
                                            "findPreference", "clock_witness_history");
                                    if (exist != null) {
                                        return;
                                    }
                                    Object ctx = XposedHelpers.callMethod(fragment, "getContext");
                                    if (!(ctx instanceof Context)) {
                                        ctx = XposedHelpers.callMethod(fragment, "getActivity");
                                    }
                                    if (!(ctx instanceof Context)) {
                                        return;
                                    }
                                    Object pref = XposedHelpers.newInstance(prefClass, ctx);
                                    XposedHelpers.callMethod(pref, "setKey", "clock_witness_history");
                                    XposedHelpers.callMethod(pref, "setTitle", "闹钟响铃记录");
                                    XposedHelpers.callMethod(pref, "setSummary",
                                            "每次闹钟的登记 / 触发 / 响铃时长 / 结束原因");
                                    XposedHelpers.callMethod(pref,
                                            "setOnPreferenceClickListener", listener);
                                    XposedHelpers.callMethod(screen, "addPreference", pref);
                                    Recorder.log("settings entry injected");
                                } catch (Throwable t) {
                                    Recorder.log("inject settings entry failed: " + t);
                                }
                            }
                        });
            }
        });
    }

    private void hookDelegate(final ClassLoader cl, final String className,
            final boolean hasVolumeField) {
        safe(className + ".play", new Thunk() {
            @Override
            public void run() throws Throwable {
                Class<?> c = XposedHelpers.findClass(className, cl);
                XposedHelpers.findAndHookMethod(c, "play",
                        Context.class, android.net.Uri.class, findAlarmClass(cl),
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                boolean ok = Boolean.TRUE.equals(param.getResult());
                                int vol = -1;
                                if (hasVolumeField) {
                                    try {
                                        vol = XposedHelpers.getIntField(param.thisObject,
                                                "mSystemVolume");
                                    } catch (Throwable ignored) {
                                    }
                                }
                                Recorder.onAudioResult((Context) param.args[0], ok, vol);
                            }
                        });
            }
        });
    }

    private Class<?> findAlarmClass(ClassLoader cl) {
        // 已在 handleLoadPackage 里成功 findClass 过，这里必然命中缓存
        return XposedHelpers.findClass(C_ALARM, cl);
    }

    /** 复用宿主自己的解析函数，从 Intent 里取出 Alarm 对象 */
    private static Object parseAlarm(ClassLoader cl, Intent intent) {
        if (intent == null) {
            return null;
        }
        try {
            Class<?> c = XposedHelpers.findClass(C_ALARM_HELPER, cl);
            return XposedHelpers.callStaticMethod(c, "parseAlarmFromRawDataIntent", intent);
        } catch (Throwable t) {
            Recorder.log("parseAlarm failed: " + t);
            return null;
        }
    }

    private interface Thunk {
        void run() throws Throwable;
    }

    /** 每个钩子独立兜底：单个钩子失败绝不影响时钟应用运行 */
    private static void safe(String what, Thunk t) {
        try {
            t.run();
        } catch (Throwable e) {
            Recorder.log("hook failed: " + what + " -> " + e);
        }
    }
}
