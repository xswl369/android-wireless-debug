package com.wirelessdebug.demo;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.wirelessdebug.PairState;
import com.wirelessdebug.service.AdbShellController;
import com.wirelessdebug.service.ShizukuController;

/**
 * 无线调试助手 Demo 主界面：
 * 一键自动配对（录屏识别配对码）/ 连接状态检测 / 执行 shell 命令 / 重置配对。
 */
public class MainActivity extends Activity {
    private TextView tvStatus;
    private TextView tvLog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        DeviceSetupManager.onAppStart(this, this);
        refreshStatus();
        log("应用已启动，未配对时请点击「一键自动配对」");
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("无线调试助手");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#1565C0"));
        root.addView(title, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvStatus = new TextView(this);
        tvStatus.setTextSize(14);
        tvStatus.setPadding(0, dp(8), 0, dp(8));
        root.addView(tvStatus, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(button("一键自动配对（录屏识别配对码）", v -> startAutoPair()));
        root.addView(button("检测无线调试连接", v -> checkConnection()));
        root.addView(button("执行测试命令（getprop）", v -> runTestCommand()));
        root.addView(button("重置配对状态", v -> resetPairState()));

        tvLog = new TextView(this);
        tvLog.setTextSize(12);
        tvLog.setTextColor(Color.DKGRAY);
        tvLog.setPadding(0, dp(8), 0, 0);

        ScrollView sv = new ScrollView(this);
        sv.addView(tvLog, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        svLp.weight = 1;
        root.addView(sv, svLp);
        return root;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void refreshStatus() {
        boolean paired = PairState.isPaired(this);
        boolean conn = AdbShellController.isConnected();
        tvStatus.setText("配对状态：" + (paired ? "已配对" : "未配对")
                + "    连接状态：" + (conn ? "已连接" : "未连接"));
        tvStatus.setTextColor(paired ? Color.parseColor("#2E7D32") : Color.parseColor("#C62828"));
    }

    private void startAutoPair() {
        AutoPairScript.start(this);
    }

    private void checkConnection() {
        new Thread(() -> {
            final boolean ok = AdbShellController.ensureConnected();
            runOnUiThread(() -> {
                refreshStatus();
                log(ok ? "无线调试连接正常" : "未连接：请先开启「无线调试」并完成配对");
                Toast.makeText(this, ok ? "已连接" : "未连接", Toast.LENGTH_SHORT).show();
            });
        }, "wdb-check").start();
    }

    private void runTestCommand() {
        new Thread(() -> {
            final AdbShellController.Result r = AdbShellController.exec("getprop ro.build.version.release; echo ---; wm size");
            runOnUiThread(() -> {
                refreshStatus();
                if (r.ok) {
                    log("命令输出：\n" + r.output.trim());
                } else {
                    log("执行失败：\n" + r.output);
                }
            });
        }, "wdb-exec").start();
    }

    private void resetPairState() {
        PairState.clear(this);
        refreshStatus();
        log("配对状态已重置，可重新配对");
    }

    private void log(String line) {
        String cur = tvLog.getText() == null ? "" : tvLog.getText().toString();
        if (!TextUtils.isEmpty(cur)) cur = cur + "\n\n";
        tvLog.setText(cur + line);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }
}
