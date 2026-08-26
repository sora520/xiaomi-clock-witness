package com.clockwitness.hook;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.clockwitness.RecordFormat;
import com.clockwitness.RecordFormat.Rec;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.XposedHelpers;

/**
 * 响铃历史页：复用时钟自己的 SettingsActivity 承载（主题/状态栏/侧滑转场动画全部原生），
 * 页面内容在时钟进程内渲染，数据从时钟自己的内部存储读取。
 */
public final class HistoryUi {

    public static final String EXTRA_SHOW = "clock_witness_show_history";
    private static final String TAG_PAGE = "clock_witness_page";
    private static final Uri PROVIDER = Uri.parse("content://com.clockwitness.records/records");
    private static final Typeface MEDIUM =
            Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private HistoryUi() {
    }

    /** 设置项点击：启动被 hook 接管的 SettingsActivity（同任务栈，原生转场动画） */
    public static void start(Context ctx) {
        Intent it = new Intent();
        it.setClassName("com.android.deskclock",
                "com.android.deskclock.settings.SettingsActivity");
        it.putExtra(EXTRA_SHOW, true);
        ctx.startActivity(it);
    }

    /** SettingsActivity.onCreate 后调用：把历史页盖到内容区最上层（在设置 fragment 之后添加） */
    public static void attach(final Activity activity) {
        final ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
        if (content == null) {
            return;
        }
        // 等 FragmentManager 的挂载事务执行完（其投递在队列头部），再添加即可位于其上
        content.post(new Runnable() {
            @Override
            public void run() {
                View old = content.findViewWithTag(TAG_PAGE);
                if (old != null) {
                    content.removeView(old);
                }
                View page = buildPage(activity);
                page.setTag(TAG_PAGE);
                content.addView(page, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
        });
        // 原生标题栏
        try {
            Object ab = null;
            try {
                ab = XposedHelpers.callMethod(activity, "getAppCompatActionBar");
            } catch (Throwable ignored) {
            }
            if (ab == null) {
                try {
                    ab = XposedHelpers.callMethod(activity, "getSupportActionBar");
                } catch (Throwable ignored) {
                }
            }
            if (ab != null) {
                XposedHelpers.callMethod(ab, "setTitle", "闹钟响铃记录");
            } else {
                activity.setTitle("闹钟响铃记录");
            }
        } catch (Throwable t) {
            Recorder.log("set page title failed: " + t);
        }
    }

    // ---------- 页面构建（颜色全部取自时钟当前主题，自动适配深色模式） ----------

    private static View buildPage(final Activity ctx) {
        final Colors c = new Colors(ctx);

        final LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(c.page);
        applyActionBarInset(ctx, root);

        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        int side = dimen(ctx, "miuix_recyclerview_card_group_margin_start", 12);
        int listTop = dimen(ctx, "miuix_preference_rv_top_padding", 6);
        int listBottom = dimen(ctx, "miuix_preference_rv_bottom_padding", 6);
        list.setPadding(side, listTop, side, listBottom);
        fillList(ctx, list, c);

        ScrollView sc = new ScrollView(ctx);
        sc.setClipToPadding(false);
        sc.setFillViewport(true);
        sc.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        sc.addView(list);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 底部操作条
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dimen(ctx, "miuix_preference_item_min_height", 56));
        bar.setBackgroundDrawable(rounded(c.card, dp(ctx, 18)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(side, dp(ctx, 6), side, dp(ctx, 24));
        root.addView(bar, blp);
        applyBottomInset(root, bar, blp, ctx);
        bar.addView(action(ctx, c.accent, "刷新", new Runnable() {
            @Override
            public void run() {
                fillList(ctx, list, c);
            }
        }), weight());
        bar.addView(action(ctx, c.accent, "清空", new Runnable() {
            @Override
            public void run() {
                confirmClear(ctx, list, c);
            }
        }), weight());
        bar.addView(action(ctx, c.accent, "导出/分享", new Runnable() {
            @Override
            public void run() {
                shareAll(ctx);
            }
        }), weight());

        return root;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static View action(Context ctx, int color, String label, final Runnable r) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(15f);
        tv.setTypeface(MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 4), dp(ctx, 13), dp(ctx, 4), dp(ctx, 13));
        tv.setMaxLines(1);
        tv.setAutoSizeTextTypeUniformWithConfiguration(
                12, 15, 1, TypedValue.COMPLEX_UNIT_SP);
        int ripple = resolveResource(ctx, android.R.attr.selectableItemBackgroundBorderless);
        if (ripple != 0) {
            tv.setBackgroundResource(ripple);
        }
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return tv;
    }

    private static void fillList(Context ctx, LinearLayout list, Colors c) {
        list.removeAllViews();
        List<String> lines = readRecords(ctx);
        Collections.reverse(lines); // 最新在前
        if (lines.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("暂无记录\n\n请确认模块已在 LSPosed 启用并勾选时钟作用域，\n"
                    + "然后强制停止时钟应用（或重启手机）后再试。\n"
                    + "每次闹钟登记、触发、响铃结束都会汇总在这里。");
            empty.setTextColor(c.textSecondary);
            empty.setTextSize(14f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(ctx, 20), dp(ctx, 60), dp(ctx, 20), dp(ctx, 60));
            list.addView(empty);
            return;
        }
        for (String line : lines) {
            Rec r = RecordFormat.parse(line);
            list.addView(card(ctx, c, r));
        }
    }

    /** HyperOS 设置风格的圆角卡片 */
    private static View card(Context ctx, Colors c, Rec r) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundDrawable(rounded(c.card, dp(ctx, 18)));
        card.setPadding(
                dimen(ctx, "miuix_preference_item_padding_start", 16),
                dimen(ctx, "miuix_preference_item_padding_top", 14),
                dimen(ctx, "miuix_preference_item_padding_end", 16),
                dimen(ctx, "miuix_preference_item_padding_bottom", 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dimen(ctx, "miuix_preference_card_group_margin_bottom", 10);
        card.setLayoutParams(lp);

        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        View status = new View(ctx);
        int statusSize = dp(ctx, 8);
        status.setBackgroundDrawable(rounded(statusColor(c, r), statusSize / 2f));
        status.setContentDescription(statusDescription(r));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(statusSize, statusSize);
        slp.rightMargin = dp(ctx, 10);
        row1.addView(status, slp);

        TextView head = new TextView(ctx);
        head.setText(r.when);
        head.setTextColor(c.textPrimary);
        setTextSize(head, ctx, "miuix_preference_normal_text_size", 16);
        head.setTypeface(MEDIUM);
        head.setSingleLine(true);
        row1.addView(head);

        TextView title = new TextView(ctx);
        title.setText(r.title);
        title.setTextColor(c.textSecondary);
        setTextSize(title, ctx, "miuix_preference_right_text_size", 14);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.gravity = Gravity.CENTER_VERTICAL;
        tlp.leftMargin = dp(ctx, 12);
        title.setGravity(Gravity.END);
        row1.addView(title, tlp);
        card.addView(row1);

        if (r.detail != null && !r.detail.isEmpty()) {
            TextView det = new TextView(ctx);
            det.setText(r.detail);
            det.setTextColor(c.textSecondary);
            setTextSize(det, ctx, "miuix_preference_secondary_text_size", 14);
            det.setPadding(0, dp(ctx, 4), 0, 0);
            card.addView(det);
        }
        if (r.warn != null && !r.warn.isEmpty()) {
            TextView warn = new TextView(ctx);
            warn.setText(r.warn);
            warn.setTextColor(c.error);
            setTextSize(warn, ctx, "miuix_preference_secondary_text_size", 14);
            warn.setPadding(0, dp(ctx, 3), 0, 0);
            card.addView(warn);
        }
        return card;
    }

    private static void confirmClear(final Activity ctx, final LinearLayout list, final Colors c) {
        new AlertDialog.Builder(ctx)
                .setTitle("清空全部记录？")
                .setMessage("将删除所有响铃记录，不可恢复。")
                .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        new File(ctx.getFilesDir(), Recorder.LOCAL_FILE).delete();
                        try {
                            ctx.getContentResolver().delete(PROVIDER, null, null);
                        } catch (Throwable ignored) {
                        }
                        fillList(ctx, list, c);
                        Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void shareAll(Context ctx) {
        List<String> lines = readRecords(ctx);
        StringBuilder sb = new StringBuilder("闹钟见证 · 响铃记录\n\n");
        for (int i = lines.size() - 1; i >= 0; i--) {
            sb.append(RecordFormat.format(lines.get(i))).append("\n\n");
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, sb.toString());
        ctx.startActivity(Intent.createChooser(send, "导出记录"));
    }

    // ---------- 数据 ----------

    /** 优先读时钟本地文件（主存储），为空时尝试模块应用的 provider 副本 */
    private static List<String> readRecords(Context ctx) {
        List<String> out = readLocal(ctx);
        if (!out.isEmpty()) {
            return out;
        }
        return readProvider(ctx);
    }

    private static List<String> readLocal(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            File f = new File(ctx.getFilesDir(), Recorder.LOCAL_FILE);
            if (!f.exists()) {
                return out;
            }
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.trim().isEmpty()) {
                        out.add(line);
                    }
                }
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            Recorder.log("read local failed: " + t);
        }
        return out;
    }

    private static List<String> readProvider(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            Cursor c = ctx.getContentResolver().query(PROVIDER, null, null, null, null);
            if (c == null) {
                return out;
            }
            try {
                int idx = c.getColumnIndex("json");
                if (idx < 0) {
                    idx = 0;
                }
                while (c.moveToNext()) {
                    String line = c.getString(idx);
                    if (line != null && !line.trim().isEmpty()) {
                        out.add(line);
                    }
                }
            } finally {
                c.close();
            }
        } catch (Throwable t) {
            Recorder.log("read provider failed: " + t);
        }
        return out;
    }

    // ---------- 主题色 ----------

    private static class Colors {
        final int page;
        final int card;
        final int textPrimary;
        final int textSecondary;
        final int accent;
        final int error;

        Colors(Context ctx) {
            boolean dark = (ctx.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            String mode = dark ? "dark" : "light";
            int bg = resolve(ctx, android.R.attr.colorBackground, 0xFFF7F7F7);
            page = bg;
            card = namedColor(ctx, "miuix_preference_card_group_background_color_" + mode,
                    resolve(ctx, android.R.attr.colorBackgroundFloating, bg));
            textPrimary = namedColor(ctx, "miuix_preference_primary_text_color_" + mode,
                    resolve(ctx, android.R.attr.textColorPrimary, 0xFF222222));
            textSecondary = namedColor(ctx, "miuix_preference_secondary_text_color_" + mode,
                    resolve(ctx, android.R.attr.textColorSecondary, 0xFF888888));
            accent = resolveNamedAttr(ctx, "colorPrimary",
                    resolve(ctx, android.R.attr.colorAccent, 0xFF3482FF));
            error = resolveNamedAttr(ctx, "colorError", 0xFFE64545);
        }
    }

    private static void applyActionBarInset(final Activity ctx, final View page) {
        final int fallback = dimen(ctx, "action_bar_height_miui12", 148);
        page.setPadding(0, fallback, 0, 0);
        page.post(new Runnable() {
            @Override
            public void run() {
                int top = fallback;
                try {
                    Object ab = XposedHelpers.callMethod(ctx, "getAppCompatActionBar");
                    if (ab != null) {
                        Object height = XposedHelpers.callMethod(ab, "getHeight");
                        if (height instanceof Number) {
                            top = Math.max(top, ((Number) height).intValue());
                        }
                        XposedHelpers.callMethod(ab, "setAdsorptionToNoOverlay", true);
                    }
                } catch (Throwable t) {
                    Recorder.log("read action bar height failed: " + t);
                }
                if (page.getPaddingTop() != top) {
                    page.setPadding(page.getPaddingLeft(), top,
                            page.getPaddingRight(), page.getPaddingBottom());
                }
            }
        });
    }

    private static void applyBottomInset(final View root, final View bar,
            final LinearLayout.LayoutParams params, final Context ctx) {
        final int fallback = dp(ctx, 24);
        final int extra = dp(ctx, 8);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                updateBottomMargin(bar, params, Math.max(fallback,
                        Math.max(insets.getStableInsetBottom(),
                                insets.getSystemWindowInsetBottom()) + extra));
                return insets;
            }
        });
        root.post(new Runnable() {
            @Override
            public void run() {
                WindowInsets insets = root.getRootWindowInsets();
                if (insets != null) {
                    updateBottomMargin(bar, params, Math.max(fallback,
                            Math.max(insets.getStableInsetBottom(),
                                    insets.getSystemWindowInsetBottom()) + extra));
                }
                root.requestApplyInsets();
            }
        });
    }

    private static void updateBottomMargin(View bar, LinearLayout.LayoutParams params,
            int bottom) {
        if (params.bottomMargin != bottom) {
            params.bottomMargin = bottom;
            bar.setLayoutParams(params);
        }
    }

    private static int statusColor(Colors c, Rec r) {
        if (r.alert) {
            return c.error;
        }
        if ("✅".equals(r.icon)) {
            return c.accent;
        }
        return c.textSecondary;
    }

    private static String statusDescription(Rec r) {
        if (r.alert) {
            return "异常记录";
        }
        if ("✅".equals(r.icon)) {
            return "正常响铃";
        }
        if ("🔇".equals(r.icon)) {
            return "静音响铃";
        }
        return "闹钟记录";
    }

    private static void setTextSize(TextView view, Context ctx, String dimenName,
            int fallbackSp) {
        int id = resource(ctx, "dimen", dimenName);
        if (id != 0) {
            try {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                        ctx.getResources().getDimension(id));
                return;
            } catch (Throwable ignored) {
            }
        }
        view.setTextSize(fallbackSp);
    }

    private static int dimen(Context ctx, String name, int fallbackDp) {
        int id = resource(ctx, "dimen", name);
        if (id != 0) {
            try {
                return ctx.getResources().getDimensionPixelSize(id);
            } catch (Throwable ignored) {
            }
        }
        return dp(ctx, fallbackDp);
    }

    private static int namedColor(Context ctx, String name, int fallback) {
        int id = resource(ctx, "color", name);
        if (id != 0) {
            try {
                return ctx.getResources().getColor(id, ctx.getTheme());
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static int resolveNamedAttr(Context ctx, String name, int fallback) {
        int id = resource(ctx, "attr", name);
        return id == 0 ? fallback : resolve(ctx, id, fallback);
    }

    private static int resource(Context ctx, String type, String name) {
        try {
            return ctx.getResources().getIdentifier(name, type, ctx.getPackageName());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int resolveResource(Context ctx, int attr) {
        try {
            TypedValue v = new TypedValue();
            if (ctx.getTheme().resolveAttribute(attr, v, true)) {
                return v.resourceId;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int resolve(Context ctx, int attr, int fallback) {
        try {
            TypedValue v = new TypedValue();
            ctx.getTheme().resolveAttribute(attr, v, true);
            if (v.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return v.data;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(ctx.getResources().getDisplayMetrics().density * v);
    }
}
