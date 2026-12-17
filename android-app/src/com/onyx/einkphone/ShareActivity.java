package com.onyx.einkphone;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** 系统分享接收器：出现在分享列表，任意 App 分享文本/链接 → 点它 → 直接写入云端任务板 */
public class ShareActivity extends Activity {
    private Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String text = null;
        if (intent != null) {
            String type = intent.getType();
            if ("android.intent.action.SEND".equals(intent.getAction())) {
                text = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (text == null && type != null && type.startsWith("text/")) {
                    // 有些 App 把纯文本放进 EXTRA_STREAM 之外的地方，这里只处理 EXTRA_TEXT
                    text = intent.getStringExtra("android.intent.extra.TEXT");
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
                            Toast.makeText(ShareActivity.this, "已添加到墨水屏 ✓", Toast.LENGTH_SHORT).show();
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
}
