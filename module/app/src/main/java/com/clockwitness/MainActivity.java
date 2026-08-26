package com.clockwitness;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 备用查看器（时钟 app 设置页里的入口才是主要入口）。纯代码构建 UI，不依赖资源文件。 */
public class MainActivity extends Activity {

    private TextView mText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.addView(button("刷新"), lp());
        bar.addView(button("清空"), lp());
        bar.addView(button("导出/分享"), lp());
        root.addView(bar);

        mText = new TextView(this);
        mText.setTypeface(Typeface.MONOSPACE);
        mText.setTextSize(13f);
        mText.setPadding(dp(12), dp(8), dp(12), dp(16));
        mText.setTextIsSelectable(true);

        ScrollView sc = new ScrollView(this);
        sc.addView(mText);
        root.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);
        render();
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClickDispatch(v);
            }
        });
        return b;
    }

    private void onClickDispatch(View v) {
        Button b = (Button) v;
        String label = String.valueOf(b.getText());
        if ("刷新".equals(label)) {
            render();
        } else if ("清空".equals(label)) {
            confirmClear();
        } else if ("导出/分享".equals(label)) {
            share();
        }
    }

    private void render() {
        List<String> lines = readLines();
        Collections.reverse(lines); // 最新在前

        StringBuilder sb = new StringBuilder();
        sb.append("闹钟见证 · 响铃记录（").append(lines.size()).append(" 条，最新在前）\n\n");
        if (lines.isEmpty()) {
            sb.append("暂无记录。\n\n")
              .append("记录的主要存放位置在时钟应用内部：\n")
              .append("时钟 → 设置 → 闹钟设置 → 闹钟响铃记录\n\n")
              .append("（此处显示的是同步副本，部分系统限制可能导致副本为空，\n")
              .append("  不影响时钟内查看与通知。）\n");
        } else {
            for (String line : lines) {
                sb.append(RecordFormat.format(line)).append("\n\n");
            }
        }
        mText.setText(sb.toString());
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空全部记录？")
                .setMessage("将删除已保存的所有响铃记录，不可恢复。")
                .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        File f = RecordsProvider.recordFile(MainActivity.this);
                        if (f.exists() && !f.delete()) {
                            Toast.makeText(MainActivity.this, "删除失败",
                                    Toast.LENGTH_SHORT).show();
                        }
                        render();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void share() {
        List<String> lines = readLines();
        StringBuilder sb = new StringBuilder("闹钟见证 · 响铃记录\n\n");
        for (int i = lines.size() - 1; i >= 0; i--) {
            sb.append(RecordFormat.format(lines.get(i))).append("\n\n");
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, sb.toString());
        startActivity(Intent.createChooser(send, "导出记录"));
    }

    private List<String> readLines() {
        List<String> out = new ArrayList<>();
        File f = RecordsProvider.recordFile(this);
        if (!f.exists()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    out.add(line);
                }
            }
        } catch (Exception e) {
            out.add("{\"kind\":\"ERROR\",\"msg\":\"read failed: " + e + "\"}");
        }
        return out;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
