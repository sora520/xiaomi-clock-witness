package com.clockwitness;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 供时钟进程（hook 侧）写入 JSONL 记录的 ContentProvider。
 * 模块应用自身也用它存储/清空历史。
 */
public class RecordsProvider extends ContentProvider {

    private static final String TAG = "ClockWitness";
    public static final String AUTHORITY = "com.clockwitness.records";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/records");

    private static final String FILE_NAME = "records.jsonl";
    /** 超过 512KB 时只保留后半段 */
    private static final long MAX_BYTES = 512L * 1024;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        if (values == null) {
            return null;
        }
        String json = values.getAsString("json");
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        synchronized (RecordsProvider.class) {
            File f = recordFile(getContext());
            try {
                rotateIfNeeded(f);
                try (OutputStream os = new FileOutputStream(f, true)) {
                    os.write(json.replace("\n", " ").replace("\r", " ")
                            .getBytes(StandardCharsets.UTF_8));
                    os.write('\n');
                }
            } catch (IOException e) {
                Log.e(TAG, "write record failed", e);
                return null;
            }
        }
        return CONTENT_URI;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        File f = recordFile(getContext());
        if (f.exists() && f.delete()) {
            return 1;
        }
        return 0;
    }

    /** 供时钟进程的「闹钟响铃记录」弹窗读取全部记录（时间正序） */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(new String[]{"json"}, 64);
        File f = recordFile(getContext());
        if (!f.exists()) {
            return cursor;
        }
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    cursor.addRow(new Object[]{line});
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "read records failed", e);
        }
        return cursor;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.com.clockwitness.record";
    }

    public static File recordFile(android.content.Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static void rotateIfNeeded(File f) throws IOException {
        if (!f.exists() || f.length() <= MAX_BYTES) {
            return;
        }
        byte[] all = readAll(f);
        int keep = all.length / 2;
        // 从后半段的某个换行处开始保留，避免截断半行
        while (keep < all.length && all[keep] != '\n') {
            keep++;
        }
        if (keep < all.length) {
            keep++;
        }
        try (InputStream in = new ByteArrayInputStream(all, keep, all.length - keep);
             OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
