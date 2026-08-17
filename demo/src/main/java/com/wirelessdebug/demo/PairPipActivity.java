package com.wirelessdebug.demo;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.util.DisplayMetrics;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.wirelessdebug.demo.R;
import com.wirelessdebug.service.AdbPairClient;
import com.wirelessdebug.service.AdbShellController;
import com.wirelessdebug.service.PairCaptureService;
import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 无线调试配对画中画（PIP）界面——方案1：全自动截屏识别配对码。
 * 点「去开启无线调试」后请求屏幕录制（MediaProjection）授权，授权后进入 PIP：
 * 后台自动截屏，OCR 识别配对页的 6 位配对码与配对端口，识别到立即自动配对；
 * 识别失败时用户可在 PIP 中手动输入配对码点「配对」。配对成功自动回到主界面。
 */
public class PairPipActivity extends Activity {
    private static final int REQ_MP = 1001;
    private static final Pattern P_CODE = Pattern.compile("(?<!\\d)(\\d{6})(?!\\d)");
    private static final Pattern P_PORT = Pattern.compile("(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}):(\\d{2,5})");

    private static volatile PairPipActivity inst;

    private MediaProjectionManager mpManager;
    private MediaProjection mp;
    private ImageReader imageReader;
    private VirtualDisplay virtualDisplay;
    private volatile boolean capturing;
    private volatile boolean autoPaired;
    private volatile boolean pairAttempted;

    private EditText etCode;
    private TextView tvStatus;
    private Button btnPair;
    private boolean pairing;

    private int screenW;
    private int screenH;
    private int diagFrameCount;
    private int savedFrames;
    private static final int MAX_SAVED_FRAMES = 36;

    public static void closeIfOpen() {
        PairPipActivity a = inst;
        if (a != null) a.runOnUiThread(() -> {
            try { if (!a.isFinishing()) a.finish(); } catch (Throwable ignored) {}
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        inst = this;
        Log.d(TAG, "onCreate");
        diag("onCreate");
        setContentView(buildUi());
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        mpManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        requestMediaProjection();
    }

    private static final String TAG = "PairPipActivity";

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MP) {
            Log.d(TAG, "onActivityResult rc=" + resultCode + " data=" + (data != null) + " mpMgr=" + (mpManager != null));
            diag("onActivityResult rc=" + resultCode + " data=" + (data != null) + " mpMgr=" + (mpManager != null));
            if (resultCode == RESULT_OK && data != null && mpManager != null) {
                try {
                    // Android 14+ 必须先启动 mediaProjection 前台服务再获取投影
                    if (Build.VERSION.SDK_INT >= 29) {
                        Intent svc = new Intent(this, PairCaptureService.class);
                        svc.putExtra("resultCode", resultCode);
                        svc.putExtra("data", data);
                        startForegroundService(svc);
                        // 等待前台服务就绪并获取投影（主线程外轮询）
                        new Thread(() -> {
                            long deadline = System.currentTimeMillis() + 6000;
                            while (System.currentTimeMillis() < deadline) {
                                if (PairCaptureService.isReady()) break;
                                try { Thread.sleep(100); } catch (InterruptedException e) { break; }
                            }
                            mp = PairCaptureService.getProjection();
                            runOnUiThread(() -> {
                                if (mp != null) {
                                    diag("mp ok, startCapture");
                                    startCapture();
                                    setStatus(0xFF2E7D32, getString(R.string.pair_auto_watch));
                                } else {
                                    diag("mp null after wait");
                                    finish();
                                }
                            });
                        }, "mp-wait").start();
                    } else {
                        mp = mpManager.getMediaProjection(resultCode, data);
                        PairCaptureService.setProjection(resultCode, data, mp);
                        diag("mp ok, startCapture");
                        startCapture();
                        setStatus(0xFF2E7D32, getString(R.string.pair_auto_watch));
                    }
                } catch (Throwable t) {
                    diag("getMediaProjection exc: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
                    finish();
                    return;
                }
            } else {
                diag("onActivityResult else rc=" + resultCode + " data=" + (data != null) + " mpMgr=" + (mpManager != null));
                // 用户取消录屏授权：直接关闭，不留 PIP 悬浮窗
                finish();
                return;
            }
            if (resultCode == RESULT_OK) openDevSettings(); // 录屏授权后打开开发者选项，引导去开无线调试/配对页
            enterPip();
        }
    }

    @Override
    protected void onDestroy() {
        stopCapture();
        PairCaptureService.clear();
        if (inst == this) inst = null;
        super.onDestroy();
    }

    private void requestMediaProjection() {
        try {
            Intent i = mpManager.createScreenCaptureIntent();
            startActivityForResult(i, REQ_MP);
        } catch (Throwable t) {
            finish();
        }
    }

    /** 打开开发者选项页（失败回退设置首页），适配鸿蒙等 ROM。 */
    private void openDevSettings() {
        java.util.List<android.content.Intent> targets = new java.util.ArrayList<>();
        // Android 11+ 直达无线调试页，少一步「开发者选项 → 无线调试」
        if (Build.VERSION.SDK_INT >= 30) {
            try { targets.add(new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")); } catch (Throwable ignored) {}
        }
        targets.add(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        targets.add(new Intent(Settings.ACTION_SETTINGS));
        for (android.content.Intent i : targets) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(i);
                return;
            } catch (Throwable ignored) {}
        }
    }

    private void enterPip() {
        if (Build.VERSION.SDK_INT >= 26) {
            getWindow().getDecorView().postDelayed(() -> {
                try {
                    enterPictureInPictureMode(new PictureInPictureParams.Builder()
                            .setAspectRatio(new Rational(3, 4))
                            .build());
                } catch (Throwable ignored) {
                }
            }, 300);
        }
        // 超时守卫：5 分钟未配对成功自动关闭，避免 PIP 悬浮窗一直挂在屏幕上
        scheduleAutoClose();
        // 配对守护：用户手动在系统设置里完成配对时 app 无法直接感知，
        // 轮询无线调试连接，一旦连通（配对已生效）自动回到主界面
        startPairedWatchdog();
    }

    /** 配对成功：标记已配对，关闭 PIP，回到 AI 对话主界面（前台启动 + shell 兜底）。 */
    private void returnToMain() {
        try {
            if (autoPaired && (isFinishing() || isDestroyed())) return;
            autoPaired = true;
            DeviceSetupManager.markPaired(this);
            Toast.makeText(this, R.string.wireless_pair_success, Toast.LENGTH_SHORT).show();
            new Thread(AdbShellController::ensureConnected).start();
            stopCapture();
            finish();
            try {
                Intent home = new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(home);
            } catch (Throwable ignored) {}
            // 兜底：后台启动可能被系统拦截，配对成功后经 shell 通道强制回主界面
            new Thread(() -> {
                try {
                    Thread.sleep(2000);
                    AdbShellController.exec("am start --activity-single-top -n com.wirelessdebug.demo/.MainActivity");
                } catch (Throwable ignored) {}
            }, "pair-return").start();
        } catch (Throwable t) {
            Log.e(TAG, "returnToMain exc", t);
        }
    }

    /** 配对守护线程：每 2 秒轻探无线调试连接（失败有 8s 冷却），连通即判定已配对并回主界面。 */
    private void startPairedWatchdog() {
        new Thread(() -> {
            try {
                for (int i = 0; i < 300; i++) {
                    if (autoPaired || isFinishing() || isDestroyed()) return;
                    Thread.sleep(2000);
                    if (autoPaired || isFinishing() || isDestroyed()) return;
                    boolean ok;
                    try { ok = AdbShellController.isConnected() || AdbShellController.ensureConnected(); }
                    catch (Throwable t) { ok = false; }
                    if (ok) {
                        diag("watchdog: wireless channel connected, return to main");
                        runOnUiThread(this::returnToMain);
                        return;
                    }
                }
            } catch (Throwable ignored) {}
        }, "pair-watchdog").start();
    }

    /** 5 分钟未配对成功则自动关闭（防 PIP 悬挂）；配对成功或手动关闭时自动失效。 */
    private void scheduleAutoClose() {
        new Thread(() -> {
            try {
                for (int i = 0; i < 300; i++) {
                    if (isFinishing() || isDestroyed() || autoPaired) return;
                    Thread.sleep(1000);
                }
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, R.string.pair_timeout_close, Toast.LENGTH_SHORT).show();
                        finish();
                    }
                });
            } catch (Throwable ignored) {}
        }, "pair-autoclose").start();
    }

    /** 启动截屏 + OCR 自动识别配对码/端口，识别到立即自动配对。 */
    private void startCapture() {
        try {
            Log.d(TAG, "startCapture enter");
            diag("startCapture enter");
            // Android 14+ 要求 MediaProjection 配合 mediaProjection 类型前台服务
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    startForegroundService(new Intent(this, PairCaptureService.class));
                } catch (Throwable ignored) {}
            }
            // Android 14+ 强制：必须先注册 MediaProjection.Callback 再 createVirtualDisplay，
            // 否则抛 "Must register a callback before starting capture"
            if (mp != null) {
                mp.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() {
                        capturing = false;
                        try { stopService(new Intent(PairPipActivity.this, PairCaptureService.class)); } catch (Throwable ignored) {}
                    }
                }, null);
            }
            imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2);
            virtualDisplay = mp.createVirtualDisplay("pair-capture", screenW, screenH,
                    getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, null);
            capturing = true;
            Log.d(TAG, "capture started, thread launching");
            diag("capture started");
            new Thread(this::captureLoop, "pair-ocr").start();
        } catch (Throwable t) {
            Log.e(TAG, "startCapture fail: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            diag("startCapture fail: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            setStatus(0xFFCC0000, getString(R.string.pair_auto_manual));
        }
    }

    private void stopCapture() {
        capturing = false;
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Throwable ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Throwable ignored) {}
        try { if (mp != null) mp.stop(); } catch (Throwable ignored) {}
        try { stopService(new Intent(this, PairCaptureService.class)); } catch (Throwable ignored) {}
        virtualDisplay = null;
        imageReader = null;
        mp = null;
    }

    private void captureLoop() {
        TessBaseAPI tess = null;
        try {
            String dataPath = getFilesDir() + File.separator; // tess-two: datapath 需为含 tessdata 子目录的父目录
            ensureTessData(dataPath + "tessdata" + File.separator);
            Log.d(TAG, "captureLoop enter, tess init...");
            diag("captureLoop enter");
            java.io.File tf = new java.io.File(dataPath + "tessdata" + File.separator + "eng.traineddata");
            diag("traineddata exists=" + tf.exists() + " len=" + tf.length());
            StringBuilder abis = new StringBuilder();
            for (String a : Build.SUPPORTED_ABIS) abis.append(a).append(",");
            diag("abis=" + abis);
            int[] oems = {TessBaseAPI.OEM_LSTM_ONLY, TessBaseAPI.OEM_DEFAULT, TessBaseAPI.OEM_TESSERACT_ONLY, TessBaseAPI.OEM_TESSERACT_LSTM_COMBINED};
            for (int oem : oems) {
                try {
                    TessBaseAPI t = new TessBaseAPI();
                    boolean ok = t.init(dataPath, "eng", oem);
                    diag("init oem=" + oem + " -> " + ok);
                    if (ok) { tess = t; break; }
                    t.recycle();
                } catch (Throwable e) {
                    diag("init oem=" + oem + " exc: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
                }
            }
            if (tess == null) {
                diag("tess all init FAIL");
                runOnUiThread(() -> setStatus(0xFFCC0000, getString(R.string.pair_auto_manual)));
                return;
            }
            tess.setVariable("tessedit_char_whitelist", "0123456789:.- ");
        } catch (Throwable t) {
            runOnUiThread(() -> setStatus(0xFFCC0000, getString(R.string.pair_auto_manual)));
            diag("tess init exc: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            return;
        }
        // 滑动窗口投票：最近 3 帧中 ≥2 帧相同即确认（容忍单帧 OCR 噪声），
        // 避免"识别到码填入后一直等待"——旧逻辑要求连续 2 帧完全一致，OCR 一位误识即永远不触发。
        java.util.LinkedList<String> recent = new java.util.LinkedList<>();
        java.util.ArrayList<String> history = new java.util.ArrayList<>();
        long lastTryMs = 0;
        while (capturing && !autoPaired) {
            Bitmap bmp = grabFrame();
            if (bmp != null) {
                if (savedFrames < MAX_SAVED_FRAMES) {
                    savedFrames++;
                    saveFrame(bmp, String.format(java.util.Locale.US, "frame_%03d_%d.png", savedFrames, System.currentTimeMillis() / 1000));
                }
                try {
                    OcrHit hit = recognizeFrame(tess, bmp);
                    String code = hit.code;
                    java.util.List<Integer> ports = hit.ports;
                    int port = ports.isEmpty() ? -1 : ports.get(0);
                    if (code != null) {
                        Log.d(TAG, "ocr code=" + code + " port=" + port); diag("ocr code=" + code + " port=" + port);
                        recent.addLast(code);
                        history.add(code);
                        if (history.size() > 60) history.remove(0);
                        if (recent.size() > 3) recent.removeFirst();
                        String best = null;
                        int bestCnt = 0;
                        for (String c : recent) {
                            int cnt = 0;
                            for (String c2 : recent) if (c.equals(c2)) cnt++;
                            if (cnt > bestCnt) { bestCnt = cnt; best = c; }
                        }
                        // 确认后立即配对；同码 1.5s 节流，码变化后自然进入下一轮
                        if (bestCnt >= 2 && !autoPaired && best != null) {
                            long now = System.currentTimeMillis();
                            if (now - lastTryMs >= 1500) {
                                lastTryMs = now;
                                final String confirmed = best;
                                runOnUiThread(() -> {
                                    setStatus(0xFF2E7D32, getString(R.string.pair_auto_found, confirmed));
                                    if (etCode != null) etCode.setText(confirmed);
                                });
                                doAutoPair(confirmed, ports, history);
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            try { Thread.sleep(900); } catch (InterruptedException e) { break; }
        }
    }

    /** OCR 识别配对码：剥离状态栏时间前缀（而非跳过整行，避免时间与码粘连时丢码），行内 NBSP->空格 + 空白/横线归一化后再取 6 位连续数字。 */
    private String extractCode(String text) {
        if (text == null) return null;
        for (String line : text.split("\\r?\\n")) {
            String s = line.replace('\u00A0', ' ');
            // 剥离行首状态栏时间（如 15:10:41 / 15:10 / 13:50），再扫描剩余部分
            s = s.replaceFirst("^\\s*\\d{1,2}:\\d{2}(:\\d{2})?\\s*", "");
            String norm = s.replaceAll("(?<=\\d)[\\s\\-]*(?=\\d)", "");
            Matcher m = P_CODE.matcher(norm);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    /** 提取配对端口候选：优先取配对码之后最近出现的 ip:port（配对弹窗内的端口），其余按距离排序。 */
    private java.util.List<Integer> extractPorts(String text, String code) {
        java.util.List<Integer> ports = new java.util.ArrayList<>();
        if (text == null) return ports;
        Matcher m = P_PORT.matcher(text);
        int codeIdx = code != null ? text.indexOf(code) : -1;
        java.util.ArrayList<int[]> near = new java.util.ArrayList<>();
        while (m.find()) {
            int port;
            try { port = Integer.parseInt(m.group(2)); } catch (Exception ignored) { continue; }
            if (codeIdx >= 0) {
                int end = codeIdx + code.length();
                int dist = m.start() >= end ? m.start() - end : (end - m.start()) + 100000;
                near.add(new int[]{dist, port});
            } else {
                ports.add(port);
            }
        }
        near.sort((a, b) -> Integer.compare(a[0], b[0]));
        for (int[] p : near) ports.add(p[1]);
        return ports;
    }

    private void doAutoPair(final String code, final java.util.List<Integer> ports, final java.util.List<String> history) {
        new Thread(() -> {
            // 候选码：确认码 +（检测到"首数字丢失"证据时）0-9 补首变体
            java.util.List<String> codeVariants = new java.util.ArrayList<>();
            codeVariants.add(code);
            if (code != null && code.length() == 6) {
                String suffix5 = code.substring(1);
                boolean suffixEvidence = false;
                if (history != null) {
                    for (String h : history) {
                        if (h != null && h.length() == 6 && !h.equals(code) && h.substring(1).equals(suffix5)) {
                            suffixEvidence = true;
                            break;
                        }
                    }
                }
                // OCR 常掉首位（如 724387 识别成 124387）：补首并发尝试，错误码秒级失败不阻塞
                if (suffixEvidence) {
                    diag("suffix evidence " + suffix5 + " -> prefix completion");
                    for (int i = 0; i <= 9; i++) {
                        String v = i + suffix5;
                        if (!codeVariants.contains(v)) codeVariants.add(v);
                    }
                }
            }
            // 优先立即尝试 OCR 已识别端口（画面直接给出，秒级配对）；失败再走 mDNS/扫描兜底
            java.util.LinkedHashSet<Integer> candidates = new java.util.LinkedHashSet<>();
            if (ports != null) candidates.addAll(ports);
            AdbPairClient.Result r = tryPairCodeVariants(codeVariants, candidates);
            if (r == null || !r.ok) {
                // mDNS + 本地扫描兜底（mDNS 在鸿蒙常超时约 3.5s，仅失败路径触发）
                int mdns = 0;
                try { mdns = AdbShellController.findPairPort(this); } catch (Throwable ignored) {}
                java.util.List<Integer> scanned = AdbShellController.scanPairPorts();
                diag("findPairPort -> " + mdns + " scanPairPorts -> " + scanned);
                candidates.clear();
                if (mdns > 0) candidates.add(mdns);
                candidates.addAll(scanned);
                r = tryPairCodeVariants(codeVariants, candidates);
            }
            final AdbPairClient.Result rr = r;
            runOnUiThread(() -> {
                if (rr != null && rr.ok) {
                    returnToMain();
                } else {
                    // 轮次制：本次失败不弹 Toast 不阻塞，等待下一轮新确认码重试（配对服务器允许 20 次尝试）
                    pairing = false;
                    setStatus(0xFFCC0000, getString(R.string.wireless_pair_fail)
                            + (rr != null ? rr.message : getString(R.string.wireless_pair_no_port)));
                }
            });
        }, "pair-auto").start();
    }

    /** 并发尝试所有（码 x 端口）组合，第一个成功即返回（避免串行等待导致长时间无反馈）。 */
    private AdbPairClient.Result tryPairCodeVariants(java.util.List<String> codes, java.util.Collection<Integer> candidates) {
        if (codes == null || codes.isEmpty() || candidates == null || candidates.isEmpty()) return null;
        java.util.ArrayList<String[]> tasks = new java.util.ArrayList<>();
        for (String c : codes) for (int p : candidates) tasks.add(new String[]{c, String.valueOf(p)});
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(8, Math.max(2, tasks.size())));
        final java.util.concurrent.atomic.AtomicReference<AdbPairClient.Result> winner =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(tasks.size());
        final java.util.concurrent.CountDownLatch win = new java.util.concurrent.CountDownLatch(1);
        for (String[] t : tasks) {
            pool.execute(() -> {
                try {
                    if (winner.get() != null) return;
                    int port = Integer.parseInt(t[1]);
                    String host = AdbShellController.pairHostFor(port);
                    if (host == null) host = "127.0.0.1";
                    AdbPairClient.Result r = AdbPairClient.pair(host, port, t[0]);
                    diag("pair try code=" + t[0] + " host=" + host + " port=" + port + " ok=" + r.ok + " msg=" + r.message);
                    if (r.ok) { winner.compareAndSet(null, r); win.countDown(); }
                } catch (Throwable t2) {
                    diag("pair try exc port=" + t[1] + ": " + (t2.getMessage() != null ? t2.getMessage() : t2.toString()));
                } finally {
                    done.countDown();
                }
            });
        }
        pool.shutdown();
        // 任一任务成功立即返回（毫秒级），不再等待其余失败任务（每个 connect 超时 3s 会把回调拖到 20s+）
        try { win.await(20, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        if (winner.get() != null) {
            pool.shutdownNow();
            return winner.get();
        }
        try { done.await(20, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        pool.shutdownNow();
        return winner.get();
    }

    private LinearLayout buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(14), pad, dp(14));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1E1E28);
        bg.setCornerRadius(dp(16));
        root.setBackground(bg);

        TextView title = new TextView(this);
        title.setText(R.string.pair_overlay_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        tvStatus = new TextView(this);
        tvStatus.setTextColor(0xFFBBBBBB);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatus.setPadding(0, dp(8), 0, 0);
        tvStatus.setGravity(Gravity.CENTER);
        root.addView(tvStatus);

        etCode = new EditText(this);
        etCode.setHint(R.string.guide_pair_code_hint);
        etCode.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etCode.setSingleLine(true);
        etCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        etCode.setGravity(Gravity.CENTER);
        etCode.setPadding(0, dp(6), 0, dp(6));
        LinearLayout.LayoutParams lpCode = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpCode.topMargin = dp(10);
        etCode.setLayoutParams(lpCode);
        root.addView(etCode);

        btnPair = new Button(this);
        btnPair.setText(R.string.guide_pair_btn);
        btnPair.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnPair.setAllCaps(false);
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpBtn.topMargin = dp(10);
        btnPair.setLayoutParams(lpBtn);
        root.addView(btnPair);

        btnPair.setOnClickListener(v -> startPair());

        Button btnClose = new Button(this);
        btnClose.setText(R.string.pair_close);
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnClose.setAllCaps(false);
        LinearLayout.LayoutParams lpClose = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpClose.topMargin = dp(6);
        btnClose.setLayoutParams(lpClose);
        btnClose.setOnClickListener(v -> finish());
        root.addView(btnClose);

        TextView btnDiag = new TextView(this);
        btnDiag.setText(R.string.pair_copy_diag);
        btnDiag.setTextColor(0xFF8888CC);
        btnDiag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        btnDiag.setGravity(Gravity.CENTER);
        btnDiag.setPadding(0, dp(8), 0, 0);
        btnDiag.setOnClickListener(v -> copyDiag());
        root.addView(btnDiag);
        return root;
    }

    /** 手动配对（自动识别失败时兜底）。 */
    private void startPair() {
        if (pairing) return;
        String code = etCode.getText() == null ? "" : etCode.getText().toString().trim();
        if (code.length() != 6) {
            setStatus(0xFFCC0000, getString(R.string.guide_pair_code_wrong));
            return;
        }
        pairing = true;
        btnPair.setEnabled(false);
        setStatus(0xFFBBBBBB, getString(R.string.wireless_pair_working));
        new Thread(() -> {
            int port = AdbShellController.scanPairPort();
            if (port <= 0) {
                runOnUiThread(() -> {
                    pairing = false;
                    btnPair.setEnabled(true);
                    setStatus(0xFFCC0000, getString(R.string.wireless_pair_no_port));
                });
                return;
            }
            String host = AdbShellController.pairHostFor(port);
            if (host == null) host = "127.0.0.1";
            AdbPairClient.Result r = AdbPairClient.pair(host, port, code);
            runOnUiThread(() -> {
                if (r.ok) {
                    DeviceSetupManager.markPaired(this);
                    Toast.makeText(this, R.string.wireless_pair_success, Toast.LENGTH_SHORT).show();
                    new Thread(AdbShellController::ensureConnected).start();
                    stopCapture();
                    finish();
                    try {
                        Intent home = new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(home);
                    } catch (Throwable ignored) {}
                } else {
                    pairing = false;
                    btnPair.setEnabled(true);
                    setStatus(0xFFCC0000, getString(R.string.wireless_pair_fail) + r.message);
                }
            });
        }, "pip-pair").start();
    }

    /** 保存 MediaProjection 原始帧到 files/frames，用于诊断鸿蒙是否对系统弹窗脱敏。 */
    private void saveFrame(Bitmap bmp, String name) {
        try {
            File dir = new File(getFilesDir(), "frames");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, name);
            FileOutputStream out = new FileOutputStream(f);
            try { bmp.compress(Bitmap.CompressFormat.PNG, 100, out); } finally { out.close(); }
        } catch (Throwable ignored) {}
    }

        private void diag(String s) {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "pip_diag.txt");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            out.write((System.currentTimeMillis() + " " + s + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
        } catch (Throwable ignored) {}
    }

    /** 复制诊断信息到剪贴板，便于新设备反馈定位。 */
    private void copyDiag() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("state: mp=").append(mp != null).append(" capturing=").append(capturing)
              .append(" pairing=").append(pairing).append(" autoPaired=").append(autoPaired)
              .append(" screen=").append(screenW).append("x").append(screenH).append("\n");
            java.io.File f = new java.io.File(getFilesDir(), "pip_diag.txt");
            if (f.exists()) {
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                byte[] buf = new byte[(int) f.length()];
                int off = 0;
                while (off < buf.length) {
                    int r = in.read(buf, off, buf.length - off);
                    if (r < 0) break;
                    off += r;
                }
                in.close();
                sb.append(new String(buf, java.nio.charset.StandardCharsets.UTF_8));
            }
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("pip_diag", sb.toString()));
            Toast.makeText(this, R.string.pair_diag_copied, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败: " + (t.getMessage() != null ? t.getMessage() : t.toString()), Toast.LENGTH_LONG).show();
        }
    }

    private void setStatus(int color, String text) {
        if (tvStatus != null) {
            tvStatus.setTextColor(color);
            tvStatus.setText(text);
        }
    }

    private Bitmap grabFrame() {
        if (imageReader == null) return null;
        Image img = null;
        try {
            img = imageReader.acquireLatestImage();
            if (img == null) return null;
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return null;
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * screenW;
            Bitmap bmp = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buffer);
            if (rowPadding > 0) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, screenW, screenH);
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        } finally {
            if (img != null) img.close();
        }
    }

    private String ocrText(TessBaseAPI tess, Bitmap bmp) {
        tess.setImage(bmp);
        return tess.getUTF8Text();
    }

    /** 单帧识别：中央裁剪放大/反色等变体依次 OCR，首个命中即返回（兼容深色模式、小字、异形弹窗）。 */
    private OcrHit recognizeFrame(TessBaseAPI tess, Bitmap frame) {
        OcrHit hit = new OcrHit();
        int vIdx = 0;
        java.util.List<Bitmap> variants = buildVariants(frame);
        for (Bitmap v : variants) {
            boolean fullFrame = (v == frame); // 全屏兜底仅诊断：状态栏时间等噪声会被误识别为配对码
            String text = null;
            try {
                text = ocrText(tess, v);
            } catch (Throwable t) {
                diag("ocr variant exc: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            }
            if (text != null && !text.trim().isEmpty()) {
                if (diagFrameCount < 3) {
                    diag("ocr variant " + vIdx + " text: " + text.substring(0, Math.min(160, text.length())).replace("\n", " "));
                }
                String code = extractCode(text);
                if (code != null) {
                    if (fullFrame) {
                        diag("ocr fullframe code=" + code + " candidate");
                    }
                    hit.code = code;
                    hit.ports = extractPorts(text, code);
                    if (hit.ports.isEmpty()) hit.ports = extractPortsLoose(text, code);
                    if (vIdx > 0) diag("ocr hit via variant " + vIdx);
                    return hit;
                }
            }
            vIdx++;
        }
        diagFrameCount++;
        return hit;
    }

    /** 构造 OCR 变体：多段裁剪(适配 Android 居中/鸿蒙偏下等不同弹窗位置)灰度化 -> 放大；深色页反色优先；全屏原图兜底。 */
    private java.util.List<Bitmap> buildVariants(Bitmap frame) {
        java.util.List<Bitmap> out = new java.util.ArrayList<>();
        try {
            int w = frame.getWidth(), h = frame.getHeight();
            int[][] bands = { {15, 25, 70, 55}, {15, 50, 70, 42} };
            for (int[] b : bands) {
                int x0 = w * b[0] / 100, y0 = h * b[1] / 100, cw = w * b[2] / 100, ch = h * b[3] / 100;
                if (ch < 180 || y0 + ch > h || cw < 300) continue;
                try {
                    Bitmap crop = Bitmap.createBitmap(frame, x0, y0, cw, ch);
                    int bright = avgBrightness(crop);
                    Bitmap gray = toGrayscale(crop);
                    boolean dark = bright < 100;
                    diag("crop band y0=" + b[1] + " bright=" + bright + " dark=" + dark + " size=" + cw + "x" + ch);
                    if (dark) {
                        Bitmap inv = invert(gray);
                        out.add(scaleToWidth(binarize(inv), 1080));
                        out.add(scaleToWidth(inv, 1080));
                    } else {
                        out.add(scaleToWidth(binarize(gray), 1080));
                        out.add(scaleToWidth(gray, 1080));
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            diag("variant crop exc: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
        }
        out.add(frame);
        return out;
    }

    /** 平均亮度（采样到 64x64 统计 Y 分量），用于深色模式/反色判断。 */
    private int avgBrightness(Bitmap b) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(b, 64, 64, true);
            int[] px = new int[4096];
            small.getPixels(px, 0, 64, 0, 0, 64, 64);
            long sum = 0;
            for (int v : px) {
                int r = (v >> 16) & 0xff, g = (v >> 8) & 0xff, bl = v & 0xff;
                sum += (r * 30 + g * 59 + bl * 11) / 100;
            }
            return (int) (sum / px.length);
        } catch (Throwable t) {
            return 128;
        }
    }

    /** Otsu 自适应二值化：大幅提升 Tesseract LSTM 对大号数字的识别率。 */
    private Bitmap binarize(Bitmap gray) {
        try {
            int w = gray.getWidth(), h = gray.getHeight();
            int[] px = new int[w * h];
            gray.getPixels(px, 0, w, 0, 0, w, h);
            long[] hist = new long[256];
            for (int v : px) hist[(v >> 16) & 0xff]++;
            int total = w * h;
            double sum = 0;
            for (int i = 0; i < 256; i++) sum += i * hist[i];
            double sumB = 0, wB = 0, maxVar = -1;
            int thr = 127;
            for (int i = 0; i < 256; i++) {
                wB += hist[i];
                if (wB == 0) continue;
                double wF = total - wB;
                if (wF == 0) break;
                sumB += i * hist[i];
                double mB = sumB / wB, mF = (sum - sumB) / wF;
                double var = wB * wF * (mB - mF) * (mB - mF);
                if (var > maxVar) { maxVar = var; thr = i; }
            }
            for (int i = 0; i < px.length; i++) {
                int g = (px[i] >> 16) & 0xff;
                px[i] = g > thr ? 0xFFFFFFFF : 0xFF000000;
            }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable t) {
            return gray;
        }
    }

    private Bitmap toGrayscale(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(0);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        c.drawBitmap(src, 0, 0, p);
        return out;
    }

    private Bitmap invert(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        float[] inv = {
                -1f, 0, 0, 0, 255,
                0, -1f, 0, 0, 255,
                0, 0, -1f, 0, 255,
                0, 0, 0, 1f, 0
        };
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(new android.graphics.ColorMatrix(inv)));
        c.drawBitmap(src, 0, 0, p);
        return out;
    }

    /** 等比例缩放到指定最大宽度（提升小字号识别率；过宽原图不放大）。 */
    private Bitmap scaleToWidth(Bitmap src, int maxW) {
        int w = src.getWidth(), h = src.getHeight();
        if (w <= maxW) return src;
        int nh = Math.max(1, h * maxW / w);
        return Bitmap.createScaledBitmap(src, maxW, nh, true);
    }

    /** 端口兜底提取：码之后 ":" 或 "端口/port" 后的 4-5 位数字（ip:port 完整匹配失败时使用）。 */
    private java.util.List<Integer> extractPortsLoose(String text, String code) {
        java.util.List<Integer> ports = new java.util.ArrayList<>();
        if (text == null) return ports;
        int codeIdx = code != null ? text.indexOf(code) : -1;
        String tail = codeIdx >= 0 ? text.substring(Math.min(text.length(), codeIdx + code.length())) : text;
        Matcher m = Pattern.compile("(?::|端口|port|Port)\\s*(\\d{4,5})").matcher(tail);
        while (m.find()) {
            try { ports.add(Integer.parseInt(m.group(1))); } catch (Exception ignored) {}
        }
        return ports;
    }

    private static class OcrHit {
        String code;
        java.util.List<Integer> ports = new java.util.ArrayList<>();
    }

    private void ensureTessData(String dataPath) {
        File dir = new File(dataPath);
        if (!dir.exists()) dir.mkdirs();
        File target = new File(dir, "eng.traineddata");
        if (target.exists() && target.length() > 100000) return;
        try (InputStream in = getAssets().open("tessdata/eng.traineddata");
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Throwable t) {
            throw new RuntimeException("tessdata copy failed", t);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}











