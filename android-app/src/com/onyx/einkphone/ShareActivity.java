package com.onyx.einkphone;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.InputStream;

/** 系统分享接收器：出现在分享列表。
 *  文本分享 → 原文发送；文件分享 → 取文件内容前段字符串 + " at " + 文件名 发送。 */
public class ShareActivity extends Activity {
    private static final int READ_BYTES = 4096;   // 最多读多少字节用于提取内容
    private static final int MAX_SNIPPET = 300;   // 内容片段最长字符数

    private Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String text = null;
        if (intent != null && "android.intent.action.SEND".equals(intent.getAction())) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null || text.trim().length() == 0) {
                Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (stream instanceof Uri) {
                    text = describeFile((Uri) stream);
                }
            }
        }
        final String msg = (text == null) ? "" : text.trim();
        if (msg.length() == 0) {
            Toast.makeText(this, "分享内容为空", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    CloudApi.add(msg);
                    ui.post(new Runnable() {
                        public void run() {
                            Toast.makeText(ShareActivity.this, "已添加到 one-todo ✓", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            Toast.makeText(ShareActivity.this, "添加失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
                try { Thread.sleep(900); } catch (InterruptedException e) {}
                finish();
            }
        }, "share-add").start();
    }

    /** 文件分享 → 内容片段 + " at " + 文件名 */
    private String describeFile(Uri uri) {
        String name = queryDisplayName(uri);
        if (name == null || name.length() == 0) {
            String seg = uri.getLastPathSegment();
            name = (seg == null) ? "file" : seg.substring(seg.lastIndexOf('/') + 1);
        }
        String snippet = readTextSnippet(uri);
        if (snippet.length() == 0) {
            // 读不出可读内容（二进制/受限）→ 只发文件名
            return name;
        }
        return snippet + " at " + name;
    }

    /** 从 ContentResolver 查文件显示名 */
    private String queryDisplayName(Uri uri) {
        try {
            Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                try {
                    int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (i >= 0 && c.moveToFirst() && !c.isNull(i)) return c.getString(i);
                } finally {
                    c.close();
                }
            }
        } catch (Exception e) { /* 忽略，走兜底 */ }
        return null;
    }

    /** 读取文件前段，过滤掉不可打印字符（二进制文件自然剩下很少内容） */
    private String readTextSnippet(Uri uri) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            byte[] buf = new byte[READ_BYTES];
            int n = 0, r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
            if (n <= 0) return "";
            String s = new String(buf, 0, n, "UTF-8");
            if (s.length() > 0 && s.charAt(0) == '\uFEFF') s = s.substring(1); // 去 BOM
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length() && sb.length() < MAX_SNIPPET; i++) {
                char ch = s.charAt(i);
                if (ch == '\n' || ch == '\r' || ch == '\t' || ch >= 32) sb.append(ch);
            }
            String out = sb.toString().trim();
            // 可读内容太少（基本是二进制）→ 不当作文本内容
            if (out.length() < 8) return "";
            return out;
        } catch (Exception e) {
            return "";
        } finally {
            try { if (in != null) in.close(); } catch (Exception e) {}
        }
    }
}
