package com.wirelessdebug.demo;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.wirelessdebug.WdbContext;
import com.wirelessdebug.service.AdbShellController;

/**
 * 内置"自动配对脚本"：无 PC、无 root，app 用内置 adb key 自行完成无线调试配对，
 * 等价于 PC 端 `adb pair <ip>:<pairPort> <6位码>`。
 * 流程：请求屏幕录制 → 自动打开无线调试页 → OCR 识别 6 位配对码与配对端口 →
 * AdbPairClient 自动配对 → 验证 shell 控制通道。用户只需允许录屏并打开配对码页面。
 */
public class AutoPairScript {
    private static final String TAG = "AutoPairScript";

    /** 是否需要（重新）配对：未配对，或设备侧拒绝内置 key（授权失效/被撤销）。 */
    public static boolean shouldRepair(Context ctx) {
        if (ctx == null) ctx = WdbContext.get();
        return !DeviceSetupManager.isPaired(ctx) || AdbShellController.isAuthRejected();
    }

    /** 一键启动配对流程：录屏授权 → 自动打开无线调试页 → OCR 自动识别配对码 → 自动配对。 */
    public static void start(Activity activity) {
        try {
            activity.startActivity(new Intent(activity, PairPipActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (Throwable t) {
            Log.e(TAG, "start PairPipActivity failed", t);
        }
    }

    /** 需要配对时弹引导框（首次使用或授权失效重配对），否则不打扰。 */
    public static void guideIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            if (shouldRepair(WdbContext.get())) {
                DeviceSetupManager.showPairGuide(activity);
            }
        } catch (Throwable t) {
            Log.e(TAG, "guideIfNeeded failed", t);
        }
    }

    /** 配对成功收尾：标记已配对 + 后台建立并验证控制通道。 */
    public static void onPaired(Context ctx) {
        DeviceSetupManager.markPaired(ctx);
        new Thread(() -> {
            try {
                AdbShellController.ensureConnected();
            } catch (Throwable ignored) {}
        }, "autopair-verify").start();
    }
}
