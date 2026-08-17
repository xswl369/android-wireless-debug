package com.wirelessdebug.demo;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.wirelessdebug.demo.R;
import com.wirelessdebug.WdbContext;
import com.wirelessdebug.service.AdbPairClient;
import com.wirelessdebug.service.AdbShellController;

import androidx.appcompat.app.AlertDialog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 新设备自动初始化：app 启动即枚举全部可启动应用（含系统自带）并缓存，
 * 供 agent 直接使用；同时检测无线调试配对状态，未配对时弹窗引导用户
 * 打开开发者模式与无线调试并完成配对，全程无需安装任何东西。
 */
public class DeviceSetupManager {
    private static final String TAG = "DeviceSetupManager";
    private static final String PREF = "device_setup";
    private static final String PREF_APPS = "cached_apps";
    private static final String PREF_PAIRED = "paired";

    private static volatile List<AppInfo> appsCache;

    public static class AppInfo {
        public final String name;
        public final String pkg;
        AppInfo(String name, String pkg) { this.name = name; this.pkg = pkg; }
    }

    /** app 启动入口：后台刷新应用列表；未配对则立即弹引导（不等待连接检测）。 */
    public static void onAppStart(final Context ctx, final Activity activity) {
        new Thread(() -> {
            try {
                refreshApps(ctx);
            } catch (Throwable ignored) {}
        }, "device-setup").start();
        if (activity == null) return;
        checkAndGuide(ctx, activity);
    }

    /** 枚举全部可启动应用（含系统自带），缓存到内存 + SharedPreferences。 */
    public static synchronized void refreshApps(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent mainIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
            LinkedHashMap<String, String> map = new LinkedHashMap<>();
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.startsWith("com.wirelessdebug")) continue;
                CharSequence label = ri.loadLabel(pm);
                map.putIfAbsent(pkg, label != null ? label.toString() : pkg);
            }
            List<String> pkgs = new ArrayList<>(map.keySet());
            pkgs.sort(Comparator.comparing(map::get));
            List<AppInfo> apps = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            for (String p : pkgs) {
                apps.add(new AppInfo(map.get(p), p));
                sb.append(map.get(p)).append(" | ").append(p).append('\n');
            }
            appsCache = apps;
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(PREF_APPS, sb.toString()).apply();
            Log.i(TAG, "apps refreshed: " + apps.size());
        } catch (Throwable t) {
            Log.e(TAG, "refreshApps failed", t);
        }
    }

    /** 获取应用列表（内存优先，缺失时从 SharedPreferences 恢复）。 */
    public static List<AppInfo> getApps(Context ctx) {
        if (appsCache == null) {
            String s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(PREF_APPS, "");
            List<AppInfo> apps = new ArrayList<>();
            if (s != null) {
                for (String line : s.split("\n")) {
                    int i = line.lastIndexOf(" | ");
                    if (i > 0 && i + 4 < line.length()) {
                        apps.add(new AppInfo(line.substring(0, i), line.substring(i + 3).trim()));
                    }
                }
            }
            appsCache = apps.isEmpty() ? null : apps;
        }
        return appsCache != null ? appsCache : new ArrayList<>();
    }

    /** 应用列表文本（供 agent 的 apps 动作直接返回）。 */
    public static String getAppsText(Context ctx) {
        List<AppInfo> apps = getApps(ctx);
        if (apps.isEmpty()) {
            refreshApps(ctx);
            apps = getApps(ctx);
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (AppInfo a : apps) {
            if (count++ >= 150) break;
            sb.append(a.name).append(" | ").append(a.pkg).append('\n');
        }
        return sb.length() == 0 ? "no launchable apps" : sb.toString().trim();
    }

    /** 解析目标为包名：支持包名 / 应用名（完全匹配优先，再模糊匹配）。 */
    public static String resolvePackage(Context ctx, String target) {
        if (target == null) return null;
        String t = target.trim();
        if (t.isEmpty()) return null;
        PackageManager pm = ctx.getPackageManager();
        if (t.contains(".")) {
            try {
                if (pm.getLaunchIntentForPackage(t) != null) return t;
            } catch (Exception ignored) {}
        }
        List<AppInfo> apps = getApps(ctx);
        if (apps.isEmpty()) {
            refreshApps(ctx);
            apps = getApps(ctx);
        }
        String lower = t.toLowerCase(Locale.ROOT);
        String fuzzy = null;
        for (AppInfo a : apps) {
            if (a.pkg.equalsIgnoreCase(t)) return a.pkg;
            String n = a.name.toLowerCase(Locale.ROOT);
            if (n.equals(lower)) return a.pkg;
            if (fuzzy == null && n.contains(lower)) fuzzy = a.pkg;
        }
        return fuzzy;
    }

    /** 标记本设备已完成配对/授权（永久有效，之后不再弹引导）。 */
    public static void markPaired(Context ctx) {
        if (ctx == null) return;
        try {
            com.wirelessdebug.PairState.markPaired(ctx);
        } catch (Throwable ignored) {}
    }

    /** 清除配对标记（设备侧授权失效/被撤销时调用，触发下次启动重新引导配对）。 */
    public static void markUnpaired(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(PREF_PAIRED).apply();
        } catch (Throwable ignored) {}
    }

    /** 是否已完成配对/授权。 */
    public static boolean isPaired(Context ctx) {
        if (ctx == null) return false;
        try {
            return com.wirelessdebug.PairState.isPaired(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 未配对时每次启动都弹配对框；配对成功（或已有配对/已连接）才能进入软件。 */
    /** 弹配对引导框（首次使用或授权失效重配对共用）。 */
    public static void showPairGuide(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            showGuideDialog(activity);
        } catch (Throwable t) {
            Log.e(TAG, "showPairGuide failed", t);
        }
    }

    private static void checkAndGuide(Context ctx, Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (isPaired(ctx)) {
            // 已标记配对：后台轻探一次，若设备侧拒绝内置 key（授权失效/被撤销），
            // 清除标记并弹引导框，下次任务自动走重新配对流程
            new Thread(() -> {
                try {
                    boolean ok = AdbShellController.ensureConnected();
                    if (!ok && AdbShellController.isAuthRejected()) {
                        markUnpaired(ctx);
                        activity.runOnUiThread(() -> {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            try {
                                showGuideDialog(activity);
                            } catch (Throwable t) {
                                Log.e(TAG, "re-guide dialog failed", t);
                            }
                        });
                    }
                } catch (Throwable ignored) {}
            }).start();
            return;
        }
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            try {
                showGuideDialog(activity);
            } catch (Throwable t) {
                Log.e(TAG, "guide dialog failed", t);
                writeDiag(activity, "dialog failed: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            }
        });
    }

    private static boolean isDevModeEnabled(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
        } catch (Throwable t) {
            return false; // 部分 ROM 隐藏该设置，按未开启处理
        }
    }

    /** 首次配对对话框：未完成配对前不可关闭（不配对无法进入软件），配对成功自动关闭。 */
    private static AlertDialog showGuideDialog(final Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        layout.setPadding(pad, dp(activity, 6), pad, 0);

        TextView tv = new TextView(activity);
        tv.setTextSize(14);
        tv.setTextColor(0xFF333333);
        StringBuilder msg = new StringBuilder();
        msg.append(activity.getString(R.string.guide_step1)).append("\n\n");
        msg.append(activity.getString(R.string.guide_step2)).append("\n\n");
        msg.append(activity.getString(R.string.guide_step3));
        tv.setText(msg.toString());
        layout.addView(tv);

        // 阅读提示：先阅读 15 秒才能点击「去开启无线调试」，未配对成功无法进入软件
        final TextView tvReadTip = new TextView(activity);
        tvReadTip.setTextSize(12);
        tvReadTip.setTextColor(0xFF888888);
        tvReadTip.setPadding(0, dp(activity, 8), 0, 0);
        tvReadTip.setText(activity.getString(R.string.guide_read_tip));
        layout.addView(tvReadTip);

        LinearLayout rowBtns = new LinearLayout(activity);
        rowBtns.setOrientation(LinearLayout.HORIZONTAL);
        rowBtns.setGravity(android.view.Gravity.CENTER);
        layout.addView(rowBtns);

        final Button btnGo = new Button(activity);
        btnGo.setText(activity.getString(R.string.guide_go_open));
        btnGo.setTextSize(12);
        btnGo.setAllCaps(false);
        btnGo.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
        LinearLayout.LayoutParams lpGo = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnGo.setLayoutParams(lpGo);
        rowBtns.addView(btnGo);

        // 15 秒阅读倒计时：结束前「去开启无线调试」不可点击
        final long READ_SECONDS = 15L;
        btnGo.setEnabled(false);
        final android.os.Handler countHandler = new android.os.Handler(Looper.getMainLooper());
        final long countStart = android.os.SystemClock.elapsedRealtime();
        final Runnable countTick = new Runnable() {
            @Override public void run() {
                long left = READ_SECONDS - (android.os.SystemClock.elapsedRealtime() - countStart) / 1000L;
                if (left > 0L) {
                    btnGo.setText(activity.getString(R.string.guide_go_open_countdown, left));
                    countHandler.postDelayed(this, 250L);
                } else {
                    btnGo.setEnabled(true);
                    btnGo.setText(activity.getString(R.string.guide_go_open));
                }
            }
        };
        countHandler.post(countTick);

        final EditText etCode = new EditText(activity);
        etCode.setHint(activity.getString(R.string.guide_pair_code_hint));
        etCode.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etCode.setSingleLine(true);
        layout.addView(etCode);

        final EditText etPort = new EditText(activity);
        etPort.setHint(activity.getString(R.string.wireless_pair_port_hint));
        etPort.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etPort.setSingleLine(true);
        layout.addView(etPort);

        final TextView tvStatus = new TextView(activity);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(0xFFCC0000);
        tvStatus.setPadding(0, dp(activity, 4), 0, 0);
        layout.addView(tvStatus);

        final Button btnPair = new Button(activity);
        btnPair.setText(activity.getString(R.string.guide_pair_btn));
        layout.addView(btnPair);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.guide_title))
            .setView(layout)
            .setCancelable(false)
            .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((d, keyCode, e) -> keyCode == KeyEvent.KEYCODE_BACK);
        dialog.show();
        final AtomicBoolean detecting = new AtomicBoolean(false);
        final AtomicBoolean interacted = new AtomicBoolean(false);
        tvStatus.setTextColor(0xFF888888);
        tvStatus.setText(activity.getString(R.string.guide_pair_open_wifi));

        // 方案1：点「去开启无线调试」→ 收起弹窗 → 画中画（PIP）+ 屏幕录制（MediaProjection）自动识别配对码并自动配对
        btnGo.setOnClickListener(v -> {
            interacted.set(true); // 用户已操作：不再自动关闭弹窗
            // 设置页由 PairPipActivity 在录屏授权成功后打开，避免授权弹窗盖住设置页
            if (detecting.getAndSet(true)) return; // 已启动过
            dialog.dismiss();
            try {
                activity.startActivity(new Intent(activity, PairPipActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            } catch (Throwable t) {
                Log.e(TAG, "pip start failed", t);
            }
        });

        // 后台：无线调试连接成功即标记已配对；仅当用户尚未操作时自动关闭弹窗（已授权设备免打扰放行）
        new Thread(() -> {
            try {
                boolean connected = AdbShellController.isConnected() || AdbShellController.ensureConnected();
                if (connected) {
                    markPaired(activity);
                    // 留 5 秒让用户看到弹窗并操作（点击任一按钮后不再自动关闭）
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) {}
                    activity.runOnUiThread(() -> {
                        if (!interacted.get() && dialog.isShowing()) dialog.dismiss();
                    });
                }
            } catch (Throwable t) {
                Log.e(TAG, "guide check failed", t);
            }
        }, "guide-check").start();

        btnPair.setOnClickListener(v -> {
            detecting.set(false); // 手动配对时停止自动流程
            String code = etCode.getText() == null ? "" : etCode.getText().toString().trim();
            if (code.length() < 6) {
                tvStatus.setText(activity.getString(R.string.guide_pair_code_wrong));
                return;
            }
            int manual = -1;
            String ps = etPort.getText() == null ? "" : etPort.getText().toString().trim();
            if (!ps.isEmpty()) {
                try { manual = Integer.parseInt(ps); } catch (Exception ignored) {}
            }
            startPair(activity, code, manual, btnPair, tvStatus, dialog, detecting);
        });
        return dialog;
    }

    /** 执行配对：mDNS/手填端口/扫描 → AdbPairClient.pair；成功标记已配对并关闭弹窗。 */
    private static void startPair(final Activity activity, final String code, final int manualPort,
            final Button btnPair, final TextView tvStatus, final AlertDialog dialog, final AtomicBoolean detecting) {
        btnPair.setEnabled(false);
        updateGuideStatus(activity, tvStatus, dialog, 0xFF888888,
                activity.getString(R.string.wireless_pair_working));
        new Thread(() -> {
            // 1) mDNS 自动发现（Android 11/12） 2) 手填端口 3) 并发扫描兜底（Android 13+）
            int port = android.os.Build.VERSION.SDK_INT >= 33 ? -1 : AdbShellController.findPairPort(activity);
            if (port <= 0 && manualPort > 0) port = manualPort;
            if (port <= 0) port = AdbShellController.scanPairPort();
            final int fp = port;
            if (fp <= 0) {
                activity.runOnUiThread(() -> {
                    btnPair.setEnabled(true);
                    if (!dialog.isShowing()) {
                        try { dialog.show(); } catch (Throwable t) { Log.e(TAG, "re-show dialog failed", t); }
                    }
                    tvStatus.setTextColor(0xFFCC0000);
                    tvStatus.setText(activity.getString(R.string.wireless_pair_no_port));
                });
                return;
            }
            final String fcode = code;
            AdbPairClient.Result r = AdbPairClient.pair("127.0.0.1", fp, fcode);
            activity.runOnUiThread(() -> {
                if (r.ok) {
                    markPaired(activity);
                    if (detecting != null) detecting.set(false);
                    PairPipActivity.closeIfOpen();
                    dialog.dismiss();
                    Toast.makeText(activity, R.string.wireless_pair_success, Toast.LENGTH_SHORT).show();
                    new Thread(AdbShellController::ensureConnected).start();
                    // 配对成功：自动回到 AI 对话主界面
                    try {
                        Intent home = new Intent(activity, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        activity.startActivity(home);
                    } catch (Throwable t) {
                        Log.e(TAG, "back to main failed", t);
                    }
                } else {
                    btnPair.setEnabled(true);
                    if (!dialog.isShowing()) {
                        try { dialog.show(); } catch (Throwable t) { Log.e(TAG, "re-show dialog failed", t); }
                    }
                    tvStatus.setTextColor(0xFFCC0000);
                    tvStatus.setText(activity.getString(R.string.wireless_pair_fail) + r.message);
                }
            });
        }, "pair-thread").start();
    }

    /** 同步配对状态文本到配对弹窗。 */
    private static void updateGuideStatus(final Activity activity, final TextView tvStatus, final AlertDialog dialog,
            final int color, final String text) {
        activity.runOnUiThread(() -> {
            if (tvStatus != null) {
                tvStatus.setTextColor(color);
                tvStatus.setText(text);
            }
        });
    }

    private static void openDevSettings(Activity activity) {
        // 依次尝试：开发者选项页 → 设置首页（适配鸿蒙等 ROM 的入口差异），全部失败再提示手动打开
        android.content.Intent[] targets = new android.content.Intent[]{
                new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS),
        };
        for (android.content.Intent i : targets) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(i);
                return;
            } catch (Throwable ignored) {}
        }
        Toast.makeText(activity, "请手动打开：设置 → 开发者选项 → 无线调试", Toast.LENGTH_LONG).show();
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    private static void writeDiag(Context ctx, String content) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "setup_diag.txt");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            out.write((content + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
        } catch (Throwable ignored) {}
    }
}
