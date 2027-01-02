package com.fnpocket.installer;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 向导式一键安装：设置账户 → 授权常驻 → 自动从飞牛官方源拉取系统 → PRoot 构建 → 启动后台。
 */
public class MainActivity extends Activity {
    private static final int REQ_LOCAL = 1001;
    private static final int REQ_NOTIFY = 1002;
    private static final int REQ_PHONE = 1003;

    private static final int MP = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WC = LinearLayout.LayoutParams.WRAP_CONTENT;

    // 跟随系统深浅色：onCreate 时按 UI_MODE_NIGHT_MASK 取色，系统切换时 Activity 自动重建
    private boolean night = false;
    private int ACCENT, OK, WARN, SUB, MUTED, TEXT, BG, CARD, STROKE, HERO_BG, HERO_TEXT, INPUT_BG;
    private int BTN_GREEN, BTN_BLUE;

    private void applyTheme() {
        night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        BG = Color.parseColor(night ? "#0F172A" : "#F4F7FB");
        CARD = Color.parseColor(night ? "#1E293B" : "#FFFFFF");
        STROKE = Color.parseColor(night ? "#334155" : "#DCE3EC");
        TEXT = Color.parseColor(night ? "#F8FAFC" : "#0F172A");
        SUB = Color.parseColor(night ? "#94A3B8" : "#64748B");
        MUTED = Color.parseColor(night ? "#64748B" : "#94A3B8");
        ACCENT = Color.parseColor(night ? "#60A5FA" : "#1D4ED8");
        OK = Color.parseColor(night ? "#34D399" : "#15803D");
        WARN = Color.parseColor(night ? "#F87171" : "#B91C1C");
        HERO_BG = Color.parseColor(night ? "#172554" : "#E8F0FE");
        HERO_TEXT = Color.parseColor(night ? "#BFDBFE" : "#1E3A8A");
        INPUT_BG = Color.parseColor(night ? "#0F172A" : "#F3F4F6");
        BTN_GREEN = Color.parseColor("#0D9488");
        BTN_BLUE = Color.parseColor("#2563EB");
    }

    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusText;
    private LinearLayout statusCard;
    private ProgressBar progress;
    private TextView checkSummary;
    private LinearLayout checkList;
    private TextView rowNotifyState;
    private TextView rowKeepState;
    private TextView rowBatteryState;
    private TextView rowPhoneState;
    private TextView permSummary;
    private TextView btnMain;
    private TextView btnLocal;
    private TextView lanView;
    private TextView storeNote;
    private TextView btnCopyLogin;

    private EditText userEdit;
    private EditText passEdit;
    private boolean passVisible = false;

    private DeviceInfo device;
    private Manifest manifest;
    private boolean busy = false;
    private boolean done = false;
    private boolean autoOpened = false;

    // 下载速度/剩余时间平滑估算（仅在 UI 线程读写）
    private long dlLastTime = 0;
    private long dlLastBytes = 0;
    private double dlRate = 0;
    private String dlEta = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("FnPocket");
        applyTheme();

        ScrollView page = new ScrollView(this);
        page.setBackgroundColor(BG);
        page.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(16));
        page.addView(root);
        setContentView(page);
        // 状态栏跟随应用主色，避免系统默认的灰色底
        {
            android.view.Window w = getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(BG);
            android.view.View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(night
                    ? (flags & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                    : (flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
        }

        // 顶部居中品牌区：直接用应用图标，不额外造标志
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(0, dp(10), 0, dp(20));
        android.widget.FrameLayout appIcon = new android.widget.FrameLayout(this);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setColor(Color.parseColor("#1D4ED8"));
        iconBg.setCornerRadius(dp(18));
        appIcon.setBackground(iconBg);
        android.widget.ImageView iconFg = new android.widget.ImageView(this);
        iconFg.setImageResource(R.mipmap.ic_launcher_foreground);
        iconFg.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        appIcon.addView(iconFg, lp(MP, MP));
        hero.addView(appIcon, lp(dp(62), dp(62)));
        TextView title = new TextView(this);
        title.setText("FnPocket");
        title.setTextSize(22);
        title.setTextColor(TEXT);
        // 中文黑体的黑体字重：sans-serif-black 比默认 sans 的 BOLD 更厚重，
        // 与下方卡片标题的粗体风格一致，拉丁字母也不会显得细。
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL), Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(10), 0, dp(2));
        hero.addView(title, lp(MP, WC));
        TextView sub = new TextView(this);
        sub.setText("在安卓手机上运行飞牛 fnOS · 免刷机 · 免 Root");
        sub.setTextSize(12);
        sub.setTextColor(SUB);
        sub.setGravity(Gravity.CENTER);
        hero.addView(sub, lp(MP, WC));
        root.addView(hero, lp(MP, WC));

        // 状态卡
        statusCard = card(HERO_BG);
        statusText = new TextView(this);
        statusText.setText("正在检查设备…");
        statusText.setTextSize(14);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setGravity(Gravity.CENTER);
        statusText.setTextColor(HERO_TEXT);
        statusCard.addView(statusText, lp(MP, WC));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = lp(MP, dp(6));
        plp.topMargin = dp(8);
        statusCard.addView(progress, plp);
        root.addView(statusCard, cardLp());
        // 状态卡本身即主入口：已安装后直接点它进后台，不再另放一个重复的按钮
        statusCard.setOnClickListener(v -> {
            if (done) openWebUi(false);
        });

        // ① 账户
        LinearLayout accCard = card(null);
        accCard.addView(sectionTitle("飞牛账户", "用于登录 fnOS 后台"), lp(MP, WC));

        userEdit = input("用户名", Prefs.user(this), false);
        userEdit.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                getDrawable(R.drawable.ic_copy), null);
        userEdit.setCompoundDrawablePadding(dp(10));
        userEdit.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_UP
                    && ev.getX() >= userEdit.getWidth() - userEdit.getPaddingRight() - dp(32)) {
                copyText("账号", userEdit.getText().toString().trim());
                return true;
            }
            return false;
        });
        accCard.addView(userEdit, inputLp());
        passEdit = input("密码", Prefs.pass(this), true);
        passEdit.setCompoundDrawablePadding(0);
        // 密码框右侧两个图标：眼睛（左）与复制（右），复制与账号框的复制图标对齐
        android.widget.FrameLayout passWrap = new android.widget.FrameLayout(this);
        passWrap.addView(passEdit, new android.widget.FrameLayout.LayoutParams(MP, dp(44)));
        android.widget.ImageView eyePass = new android.widget.ImageView(this);
        eyePass.setImageResource(R.drawable.ic_eye_off);
        eyePass.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        android.widget.FrameLayout.LayoutParams elp = new android.widget.FrameLayout.LayoutParams(
                dp(20), dp(20), Gravity.END | Gravity.CENTER_VERTICAL);
        elp.rightMargin = dp(44);
        eyePass.setLayoutParams(elp);
        passWrap.addView(eyePass);
        android.widget.ImageView copyPass = new android.widget.ImageView(this);
        copyPass.setImageResource(R.drawable.ic_copy);
        copyPass.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        android.widget.FrameLayout.LayoutParams cpl = new android.widget.FrameLayout.LayoutParams(
                dp(20), dp(20), Gravity.END | Gravity.CENTER_VERTICAL);
        cpl.rightMargin = dp(12);
        copyPass.setLayoutParams(cpl);
        passWrap.addView(copyPass);
        accCard.addView(passWrap, inputLp());

        final Runnable togglePass = () -> {
            passVisible = !passVisible;
            passEdit.setInputType(InputType.TYPE_CLASS_TEXT | (passVisible
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passEdit.setSelection(passEdit.getText().length());
            eyePass.setImageResource(passVisible ? R.drawable.ic_eye : R.drawable.ic_eye_off);
        };
        eyePass.setOnClickListener(v -> togglePass.run());
        copyPass.setOnClickListener(v -> copyText("密码", passEdit.getText().toString()));

        // 「随机生成密码」放在局域网 IP 行之上，左边缘与输入框文字对齐
        LinearLayout passRow = new LinearLayout(this);
        passRow.setOrientation(LinearLayout.HORIZONTAL);
        passRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView gen = linkButton("随机生成密码");
        gen.setTextSize(13);
        gen.setPadding(dp(4), dp(6), dp(8), dp(6));
        passRow.addView(gen);
        LinearLayout.LayoutParams prlp = lp(MP, WC);
        prlp.topMargin = dp(6);
        accCard.addView(passRow, prlp);

        // 局域网 IP 与一键复制紧跟其后，统一在「飞牛账户」卡片内
        LinearLayout lanRow = new LinearLayout(this);
        lanRow.setOrientation(LinearLayout.HORIZONTAL);
        lanRow.setGravity(Gravity.CENTER_VERTICAL);
        lanRow.setPadding(dp(3), 0, 0, dp(2));
        lanView = new TextView(this);
        lanView.setTextSize(13);
        lanView.setTypeface(Typeface.DEFAULT);
        lanView.setTextColor(ACCENT);
        lanView.setSingleLine(true);
        lanView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lanView.setVisibility(View.GONE);
        lanRow.addView(lanView, new LinearLayout.LayoutParams(0, WC, 1f));
        btnCopyLogin = linkButton("复制全部");
        btnCopyLogin.setTextSize(12);
        btnCopyLogin.setPadding(dp(10), dp(4), dp(2), dp(4));
        btnCopyLogin.setVisibility(View.GONE);
        btnCopyLogin.setOnClickListener(v -> copyLoginInfo());
        lanRow.addView(btnCopyLogin, lp(WC, WC));
        accCard.addView(lanRow, lp(MP, WC));

        TextView accHint = new TextView(this);
        accHint.setText("进入后台时自动填入账号密码");
        accHint.setTextSize(11);
        accHint.setTextColor(MUTED);
        accHint.setPadding(dp(4), dp(6), 0, 0);
        accCard.addView(accHint, lp(MP, WC));
        root.addView(accCard, cardLp());

        android.text.TextWatcher saveWatcher = new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                Prefs.save(MainActivity.this, userEdit.getText().toString().trim(),
                        passEdit.getText().toString());
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        };
        userEdit.addTextChangedListener(saveWatcher);
        passEdit.addTextChangedListener(saveWatcher);

        gen.setOnClickListener(v -> {
            passEdit.setText(Prefs.randomPassword());
            Prefs.save(this, userEdit.getText().toString().trim(), passEdit.getText().toString());
        });

        // ①.5 存储空间大小：读取手机真实可用空间，用滑动条按档位选择（小空间 4/8/16/32，大空间自动扩展）
        LinearLayout storeCard = card(null);
        storeCard.addView(sectionTitle("存储空间", "从手机剩余空间划一块作为 fnOS 存储空间"), lp(MP, WC));

        double freeGb = 0;
        try {
            StatFs sf = new StatFs(getFilesDir().getAbsolutePath());
            freeGb = sf.getAvailableBytes() / 1073741824.0;
        } catch (Exception ignore) {
        }
        // 档位不再固定死在 32 GB：4/8/16/32 始终提供，手机空间大的继续按 64/128/256/512 GB 往上扩展。
        // 可留给卷的空间 = 手机可用空间 - 系统镜像与解压占用（DeviceProbe 里的固定开销）。
        double quotaRoom = freeGb - DeviceProbe.SYSTEM_PACKAGE_GIB - DeviceProbe.SYSTEM_ROOTFS_GIB;
        int topTier = 32;
        while (topTier < 1024 && topTier * 2 <= quotaRoom) topTier *= 2;
        java.util.List<Integer> tierList = new java.util.ArrayList<>();
        for (int v = 4; v <= topTier; v *= 2) tierList.add(v);
        final int[] storeChoices = new int[tierList.size()];
        for (int i = 0; i < storeChoices.length; i++) storeChoices[i] = tierList.get(i);
        // 手机可用空间决定可选上限：超过剩余空间的档位置灰不可选；空间紧张时至少保留最小档位
        int maxIdx = 0;
        for (int i = 0; i < storeChoices.length; i++) {
            if (storeChoices[i] <= quotaRoom) maxIdx = i;
        }
        int savedGb = Prefs.storeGb(this);
        int selIdx = Math.min(1, storeChoices.length - 1);
        for (int i = 0; i < storeChoices.length; i++) {
            if (storeChoices[i] <= savedGb) selIdx = i;
        }
        if (selIdx > maxIdx) selIdx = maxIdx;

        final int selMax = maxIdx;
        LinearLayout valueRow = new LinearLayout(this);
        valueRow.setOrientation(LinearLayout.HORIZONTAL);
        valueRow.setGravity(Gravity.CENTER_VERTICAL);
        valueRow.setPadding(0, dp(12), 0, 0);
        TextView freeTv = new TextView(this);
        freeTv.setTextSize(12);
        freeTv.setTextColor(SUB);
        freeTv.setText(String.format(Locale.US, "手机可用 %.1f GB", freeGb));
        valueRow.addView(freeTv, new LinearLayout.LayoutParams(0, WC, 1f));
        final TextView valueTv = new TextView(this);
        valueTv.setTextSize(20);
        valueTv.setTextColor(ACCENT);
        valueTv.setTypeface(null, Typeface.BOLD);
        valueRow.addView(valueTv, lp(WC, WC));
        storeCard.addView(valueRow, lp(MP, WC));

        final SeekBar slider = new SeekBar(this);
        slider.setMax(storeChoices.length - 1);
        slider.setProgress(selIdx);
        // 左右留出拇指半径：轨道起止点与下方刻度共用同一对边距
        final int edge = dp(16);
        slider.setPadding(edge, dp(6), edge, dp(2));
        if (Build.VERSION.SDK_INT >= 21) {
            slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        }
        storeCard.addView(slider, lp(MP, WC));

        // 滑动节点刻度：中心与滑块实际停靠位置一一对应（档位随手机空间自动扩展）
        String[] tickLabels = new String[storeChoices.length];
        for (int i = 0; i < storeChoices.length; i++) tickLabels[i] = storeChoices[i] + " GB";
        final TickLabelsView tickView = new TickLabelsView(this, tickLabels);
        tickView.setEdges(edge, edge);
        storeCard.addView(tickView, lp(MP, WC));

        storeNote = new TextView(this);
        storeNote.setTextSize(11);
        storeNote.setTextColor(MUTED);
        storeNote.setPadding(0, dp(8), 0, 0);
        storeNote.setText(quotaRoom < storeChoices[0]
                ? "手机可用空间不足以同时容纳系统镜像、解压文件与预留空间，建议清理后再安装"
                : "调整即时生效，无需重装");
        storeCard.addView(storeNote, lp(MP, WC));

        root.addView(storeCard, cardLp());

        final int[] curIdx = {selIdx};
        final Runnable renderStore = new Runnable() {
            @Override
            public void run() {
                int idx = curIdx[0];
                valueTv.setText(storeChoices[idx] + " GB");
                tickView.setState(idx, selMax);
            }
        };
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (progress > selMax) {
                    seekBar.setProgress(selMax);
                    return;
                }
                curIdx[0] = progress;
                Prefs.setStoreGb(MainActivity.this, storeChoices[progress]);
                renderStore.run();
                refreshStorageCheck();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                // 已安装的系统也能调整容量：写回卷声明并让元数据桥重新加载，不用重装
                if (done && !busy) applyQuota(storeChoices[curIdx[0]]);
            }
        });
        renderStore.run();
        Prefs.setStoreGb(this, storeChoices[selIdx]);

        // ② 权限
        LinearLayout permCard = card(null);
        LinearLayout permText = new LinearLayout(this);
        permText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView permTitle = new TextView(this);
        permTitle.setText("运行权限");
        permTitle.setTextSize(15);
        permTitle.setTextColor(TEXT);
        permTitle.setTypeface(null, Typeface.BOLD);
        titleRow.addView(permTitle, new LinearLayout.LayoutParams(0, WC, 1f));
        permSummary = new TextView(this);
        permSummary.setTextSize(13);
        permSummary.setTypeface(Typeface.DEFAULT);
        permSummary.setTextColor(OK);
        titleRow.addView(permSummary, lp(WC, WC));
        permText.addView(titleRow, lp(MP, WC));
        TextView permHint = new TextView(this);
        permHint.setText("保持后台常驻，锁屏不中断");
        permHint.setTextSize(11);
        permHint.setTextColor(MUTED);
        permHint.setPadding(0, dp(2), 0, 0);
        permText.addView(permHint, lp(MP, WC));
        permCard.addView(permText, lp(MP, WC));
        rowNotifyState = permRow(permCard, "通知权限", "用于显示常驻运行通知", this::askNotify);
        rowKeepState = permRow(permCard, "后台保活", "前台服务 + 唤醒锁", this::toggleKeepAlive);
        rowBatteryState = permRow(permCard, "电池优化", "设为不限制，避免被系统回收", this::askBattery);
        rowPhoneState = permRow(permCard, "手机存储共享", "相册、下载共享到 fnOS", this::askPhoneStorage);
        root.addView(permCard, cardLp());

        // ③ 设备检查
        LinearLayout chkCard = card(null);
        checkSummary = new TextView(this);
        checkSummary.setText("设备检查　检测中…");
        checkSummary.setTextSize(15);
        checkSummary.setTextColor(TEXT);
        checkSummary.setTypeface(null, Typeface.BOLD);
        chkCard.addView(checkSummary, lp(MP, WC));
        checkList = new LinearLayout(this);
        checkList.setOrientation(LinearLayout.VERTICAL);
        checkList.setPadding(0, dp(8), 0, 0);
        checkList.setVisibility(View.GONE);
        chkCard.addView(checkList, lp(MP, WC));
        chkCard.setOnClickListener(v -> {
            boolean unfold = checkList.getVisibility() != View.VISIBLE;
            checkList.setVisibility(unfold ? View.VISIBLE : View.GONE);
        });
        root.addView(chkCard, cardLp());

        // 主按钮
        btnMain = primaryButton("一键安装 fnOS");
        btnMain.setBackground(rounded(CARD, dp(18)));
        btnMain.setTextColor(TEXT);
        btnMain.setEnabled(false);
        btnMain.setAlpha(0.5f);
        root.addView(btnMain, lp(MP, WC));

        // 次级操作：与上下模块同款卡片，两个等宽入口由细分隔线区分
        LinearLayout foot = card(null);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(dp(8), dp(4), dp(8), dp(4));
        btnLocal = linkButton("导入本地系统包");
        btnLocal.setGravity(Gravity.CENTER);
        btnLocal.setTextSize(14);
        btnLocal.setTextColor(TEXT);
        btnLocal.setTypeface(Typeface.DEFAULT);
        TextView btnLog = linkButton("查看日志");
        btnLog.setGravity(Gravity.CENTER);
        btnLog.setTextSize(14);
        btnLog.setTextColor(TEXT);
        btnLog.setTypeface(Typeface.DEFAULT);
        foot.addView(btnLocal, new LinearLayout.LayoutParams(0, WC, 1f));
        View footSep = new View(this);
        footSep.setBackgroundColor(STROKE);
        foot.addView(footSep, lp(dp(1), dp(20)));
        foot.addView(btnLog, new LinearLayout.LayoutParams(0, WC, 1f));
        LinearLayout.LayoutParams flp = lp(MP, WC);
        flp.topMargin = dp(10);
        root.addView(foot, flp);

        // 底部版本与项目仓库：与上方模块一致的卡片容器
        LinearLayout footInfo = card(null);
        footInfo.setOrientation(LinearLayout.HORIZONTAL);
        footInfo.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fiLp = lp(MP, WC);
        fiLp.topMargin = dp(10);
        root.addView(footInfo, fiLp);
        footInfo.setPadding(dp(16), dp(6), dp(16), dp(6));
        TextView verText = new TextView(this);
        verText.setText("版本 " + BuildConfig.VERSION_NAME);
        verText.setTextSize(14);
        verText.setTypeface(Typeface.DEFAULT);
        verText.setTextColor(TEXT);
        verText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        footInfo.addView(verText, new LinearLayout.LayoutParams(0, WC, 1f));

        TextView upd = new TextView(this);
        upd.setText("检测更新");
        upd.setTextSize(14);
        upd.setTypeface(Typeface.DEFAULT);
        upd.setTextColor(TEXT);
        upd.setPadding(dp(10), dp(6), dp(10), dp(6));
        upd.setGravity(Gravity.CENTER);
        upd.setClickable(true);
        upd.setOnClickListener(v -> checkUpdate());
        footInfo.addView(upd, new LinearLayout.LayoutParams(0, WC, 1f));

        String repoUrl = "https://github.com/mclhm8182/FnPocket";
        LinearLayout repo = new LinearLayout(this);
        repo.setOrientation(LinearLayout.HORIZONTAL);
        repo.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        repo.setPadding(dp(4), dp(6), 0, dp(6));
        android.widget.ImageView ghIcon = new android.widget.ImageView(this);
        ghIcon.setImageResource(R.drawable.ic_github);
        ghIcon.setColorFilter(TEXT);
        ghIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        repo.addView(ghIcon, lp(dp(18), dp(18)));
        TextView repoLink = new TextView(this);
        repoLink.setText("GitHub 仓库");
        repoLink.setTextSize(14);
        repoLink.setTypeface(Typeface.DEFAULT);
        repoLink.setTextColor(TEXT);
        repoLink.setSingleLine(true);
        repoLink.setPadding(dp(4), 0, 0, 0);
        repo.addView(repoLink, lp(WC, WC));
        repo.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)));
            } catch (Exception ignored) {
            }
        });
        footInfo.addView(repo, new LinearLayout.LayoutParams(0, WC, 1f));

        btnMain.setOnClickListener(v -> startInstall(null));
        btnLocal.setOnClickListener(v -> pickLocalPackage());
        btnLog.setOnClickListener(v -> startActivity(new Intent(this, LogActivity.class)));

        // 已安装且用户没有手动关闭过时，启动/更新 APK 自动恢复常驻保活
        if (LocalBuilder.isBuilt(this) && Prefs.keepAlive(this)) {
            FnService.start(this);
            ui.postDelayed(this::refreshPermRows, 800);
        }
        runProbe();
    }

    private static final String RELEASES_URL = "https://github.com/mclhm8182/FnPocket/releases";

    private void openReleases() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)));
        } catch (Exception ignored) {
        }
    }

    /** 版本比较：只比较数字段，tag 允许带 v 前缀。 */
    private static boolean isNewer(String remote, String local) {
        String r = remote.replaceFirst("^v", "");
        if (r.equals(local)) return false;
        try {
            String[] a = r.split("\\."), b = local.split("\\.");
            for (int i = 0; i < Math.min(a.length, b.length); i++) {
                int x = Integer.parseInt(a[i].replaceAll("\\D", ""));
                int y = Integer.parseInt(b[i].replaceAll("\\D", ""));
                if (x != y) return x > y;
            }
            return a.length > b.length;
        } catch (Exception e) {
            return false;
        }
    }

    /** GitHub API 在国内手机上常连不上：失败就打开 Releases 页，避免点了没反应。 */
    private void checkUpdate() {
        Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String tag = null;
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                        "https://api.github.com/repos/mclhm8182/FnPocket/releases/latest").openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(6000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "FnPocket/" + BuildConfig.VERSION_NAME);
                java.io.InputStream in = c.getInputStream();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                c.disconnect();
                tag = new org.json.JSONObject(bo.toString("UTF-8")).optString("tag_name", "");
            } catch (Exception ignored) {
            }
            final String latest = tag;
            runOnUiThread(() -> {
                if (latest == null || latest.isEmpty()) {
                    Toast.makeText(this, "无法连接更新服务，已打开下载页", Toast.LENGTH_SHORT).show();
                    openReleases();
                } else if (isNewer(latest, BuildConfig.VERSION_NAME)) {
                    new AlertDialog.Builder(this)
                            .setTitle("发现新版本")
                            .setMessage("当前 " + BuildConfig.VERSION_NAME + "，最新 " + latest)
                            .setPositiveButton("前往下载", (d, w) -> openReleases())
                            .setNegativeButton("稍后", null)
                            .show();
                } else {
                    Toast.makeText(this, "已是最新版本", Toast.LENGTH_SHORT).show();
                }
            });
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPermRows();
        ui.postDelayed(this::refreshPermRows, 800);
        if (!busy) refreshDone();
    }

    // ---------- 视图工具 ----------

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MP, WC);
        p.bottomMargin = dp(10);
        return p;
    }

    private LinearLayout.LayoutParams inputLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MP, dp(44));
        p.topMargin = dp(8);
        return p;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private GradientDrawable roundedStroke(int fill, int stroke, int radius) {
        GradientDrawable g = rounded(fill, radius);
        g.setStroke(dp(1), stroke);
        return g;
    }

    private LinearLayout card(Integer bg) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(16), dp(16), dp(16), dp(16));
        ll.setBackground(rounded(bg == null ? CARD : bg, dp(18)));
        return ll;
    }

    private LinearLayout sectionTitle(String title, String hint) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(TEXT);
        t.setTypeface(null, Typeface.BOLD);
        ll.addView(t, lp(MP, WC));
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextSize(11);
        h.setTextColor(MUTED);
        h.setPadding(0, dp(2), 0, 0);
        ll.addView(h, lp(MP, WC));
        return ll;
    }

    private EditText input(String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        e.setPadding(dp(12), 0, dp(12), 0);
        e.setBackground(roundedStroke(INPUT_BG, STROKE, dp(10)));
        int t = InputType.TYPE_CLASS_TEXT | (password
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_NORMAL);
        e.setInputType(t);
        return e;
    }

    private TextView permRow(LinearLayout parent, String title, String hint, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(2));
        row.setClickable(true);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14);
        t.setTextColor(TEXT);
        text.addView(t, lp(MP, WC));
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextSize(11);
        h.setTextColor(MUTED);
        text.addView(h, lp(MP, WC));
        row.addView(text, new LinearLayout.LayoutParams(0, WC, 1));

        TextView state = new TextView(this);
        state.setText("检查中");
        state.setTextSize(13);
        state.setTextColor(SUB);
        state.setPadding(dp(8), dp(4), dp(2), dp(4));
        row.addView(state);

        row.setOnClickListener(v -> action.run());
        parent.addView(row, lp(MP, WC));
        return state;
    }

    private TextView linkButton(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(ACCENT);
        t.setPadding(dp(8), dp(8), dp(8), dp(8));
        return t;
    }

    private TextView primaryButton(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(13), 0, dp(13));
        t.setBackground(rounded(BTN_BLUE, dp(14)));
        return t;
    }

    // ---------- 状态 ----------

    private void setStatus(String s, int color) {
        statusText.setText(s);
        boolean ready = done && color == OK;
        statusCard.setBackground(rounded(ready ? BTN_BLUE : HERO_BG, dp(18)));
        statusText.setTextColor(ready ? Color.WHITE
                : (color == WARN ? WARN : HERO_TEXT));
        statusCard.setClickable(done);
    }

    private void setMainEnabled(boolean on) {
        btnMain.setEnabled(on);
        btnMain.setAlpha(on ? 1f : 0.5f);
    }

    private void refreshPermRows() {
        boolean notifyOn = true;
        if (Build.VERSION.SDK_INT >= 24) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            notifyOn = nm != null && nm.areNotificationsEnabled();
        }
        rowNotifyState.setText(notifyOn ? "已开启" : "去开启");
        rowNotifyState.setTextColor(notifyOn ? OK : ACCENT);

        boolean keep = FnService.isRunning();
        rowKeepState.setText(keep ? "已开启" : "开启");
        rowKeepState.setTextColor(keep ? OK : ACCENT);

        boolean battery = true;
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            battery = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        }
        rowBatteryState.setText(battery ? "不限制" : "去设置");
        rowBatteryState.setTextColor(battery ? OK : ACCENT);

        boolean phone = hasPhoneStorage();
        rowPhoneState.setText(phone ? "已授权" : "去授权");
        rowPhoneState.setTextColor(phone ? OK : ACCENT);

        int ok = (notifyOn ? 1 : 0) + (keep ? 1 : 0) + (battery ? 1 : 0) + (phone ? 1 : 0);
        permSummary.setText(ok + " / 4 就绪");
        permSummary.setTextColor(ok == 4 ? OK : ACCENT);
    }

    /** Android 11+ 需要“所有文件访问权限”，低版本只需读外部存储。 */
    private boolean hasPhoneStorage() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void askPhoneStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignored) {
                    Toast.makeText(this, "请在系统设置中允许访问所有文件", Toast.LENGTH_SHORT).show();
                }
            }
        } else {
            requestPermissions(new String[]{
                    "android.permission.READ_EXTERNAL_STORAGE",
                    "android.permission.WRITE_EXTERNAL_STORAGE"}, REQ_PHONE);
        }
    }

    private void askNotify() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
        } else {
            try {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            } catch (Exception e) {
                Toast.makeText(this, "请在系统设置中允许通知", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void toggleKeepAlive() {
        if (FnService.isRunning()) {
            FnService.stop(this);
            Prefs.setKeepAlive(this, false);
            Toast.makeText(this, "已关闭后台保活", Toast.LENGTH_SHORT).show();
        } else {
            Prefs.setKeepAlive(this, true);
            FnService.start(this);
        }
        ui.postDelayed(this::refreshPermRows, 300);
    }

    private void askBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(this, "请手动在电池设置中设为不限制", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshPermRows();
    }

    // ---------- 检测与安装 ----------

    private void runProbe() {
        setStatus("正在检查设备…", ACCENT);
        new Thread(() -> {
            DeviceInfo d = DeviceProbe.probe(this);
            Manifest m = Manifest.loadBundled(this);
            FnLog.i(this, "设备自检：" + d.model + " / " + d.abi + " / Android " + d.androidRelease);
            // 覆盖升级后把 rootfs 里的兼容层/守护脚本同步到当前版本，避免旧兼容层继续生效
            if (LocalBuilder.isBuilt(this)) LocalBuilder.syncRuntime(this);
            ui.post(() -> {
                device = d;
                manifest = m;
                renderChecks(d.checks);
                updateCheckSummary();
                updateStoreNote();
                done = LocalBuilder.isBuilt(this);
                refreshDone();
            });
        }).start();
    }

    /** 存储空间卡片脚注：提示是否检测到可复用的旧系统包 */
    private void updateStoreNote() {
        if (storeNote == null || device == null) return;
        long pkg = DeviceProbe.reusablePackageBytes(this, device, manifest);
        String base = "调整即时生效，无需重装";
        storeNote.setText(pkg > 0
                ? String.format(java.util.Locale.US,
                        "已检测到之前下载的系统包（%.1f GiB），安装时直接复用、不会重新下载。%s",
                        pkg / 1073741824.0, base)
                : base);
    }

    private void updateCheckSummary() {
        if (device == null) return;
        int pass = 0;
        int warn = 0;
        for (DeviceInfo.Check c : device.checks) {
            if (c.state == DeviceInfo.Check.PASS) pass++;
            if (c.state == DeviceInfo.Check.WARN) warn++;
        }
        checkSummary.setText("设备检查　" + pass + " / " + device.checks.size() + " 项通过"
                + (warn > 0 ? "，" + warn + " 项提醒（不影响安装）" : "") + " · 点击查看");
    }

    /** 滑动条改了预留配额后，重新按“需下载镜像 + 解压 + 预留配额”评估可用存储 */
    private void refreshStorageCheck() {
        if (device == null) return;
        long pkgNeed = DeviceProbe.reusablePackageBytes(this, device, manifest);
        DeviceInfo.Check sc = DeviceProbe.storageCheck(device.availableBytes, Prefs.storeGb(this), pkgNeed);
        boolean replaced = false;
        for (int i = 0; i < device.checks.size(); i++) {
            if ("可用存储".equals(device.checks.get(i).title)) {
                device.checks.set(i, sc);
                replaced = true;
                break;
            }
        }
        if (!replaced) device.checks.add(sc);
        renderChecks(device.checks);
        updateCheckSummary();
        refreshDone();
    }

    private void renderChecks(java.util.List<DeviceInfo.Check> checks) {
        checkList.removeAllViews();
        int green = Color.parseColor("#15803D");
        int amber = Color.parseColor("#B45309");
        int red = Color.parseColor("#B91C1C");
        for (int i = 0; i < checks.size(); i++) {
            DeviceInfo.Check c = checks.get(i);
            final int color = c.state == DeviceInfo.Check.PASS ? green
                    : (c.state == DeviceInfo.Check.WARN ? amber : red);
            String icon = c.state == DeviceInfo.Check.PASS ? "✓"
                    : (c.state == DeviceInfo.Check.WARN ? "!" : "✕");
            String verdict = c.state == DeviceInfo.Check.PASS ? "通过"
                    : (c.state == DeviceInfo.Check.WARN ? "提醒（不影响安装）" : "不通过");

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, i == 0 ? dp(4) : dp(8), 0, 0);

            TextView ic = new TextView(this);
            ic.setText(icon);
            ic.setTextSize(15);
            ic.setTypeface(null, Typeface.BOLD);
            ic.setTextColor(color);
            ic.setGravity(Gravity.CENTER_HORIZONTAL);
            row.addView(ic, new LinearLayout.LayoutParams(dp(22), WC));

            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(4), 0, 0, 0);
            row.addView(body, new LinearLayout.LayoutParams(0, WC, 1f));

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = new TextView(this);
            t.setText(c.title);
            t.setTextSize(13);
            t.setTypeface(null, Typeface.BOLD);
            t.setTextColor(TEXT);
            head.addView(t, new LinearLayout.LayoutParams(0, WC, 1f));
            TextView v = new TextView(this);
            v.setText(verdict);
            v.setTextSize(11);
            v.setTextColor(color);
            head.addView(v, lp(WC, WC));
            body.addView(head, lp(MP, WC));

            TextView req = new TextView(this);
            req.setText("要求：" + c.requirement);
            req.setTextSize(11);
            req.setTextColor(SUB);
            req.setPadding(0, dp(2), 0, 0);
            body.addView(req, lp(MP, WC));

            TextView act = new TextView(this);
            act.setText("当前：" + c.actual);
            act.setTextSize(11);
            act.setTextColor(SUB);
            act.setPadding(0, dp(1), 0, 0);
            body.addView(act, lp(MP, WC));

            checkList.addView(row, lp(MP, WC));

            if (i < checks.size() - 1) {
                View sep = new View(this);
                sep.setBackgroundColor(STROKE);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MP, 1);
                slp.topMargin = dp(8);
                slp.leftMargin = dp(26);
                checkList.addView(sep, slp);
            }
        }
    }

    private void refreshDone() {
        if (device == null) return;
        boolean ok = device.isEligibleDevice();
        if (done) {
            setStatus("fnOS 已安装 · 点击进入后台  ›", OK);
            btnMain.setText("重新安装 fnOS");
                        btnCopyLogin.setVisibility(View.VISIBLE);
            if (storeNote != null) {
                storeNote.setText("已安装：拖动滑块即时调整「存储空间 1」容量上限，无需重装");
            }
            showLanUrl();
        } else {
            setStatus(ok ? "准备就绪，点下方按钮开始安装" : "这台设备暂不支持，详见设备检查", ok ? OK : WARN);
            btnMain.setText("一键安装 fnOS");
                        btnCopyLogin.setVisibility(View.GONE);
            lanView.setVisibility(View.GONE);
        }
        setMainEnabled(ok && !busy);
        btnLocal.setEnabled(!busy);
        btnLocal.setAlpha(busy ? 0.4f : 1f);
    }

    private String hostOf(String url) {
        try {
            return Uri.parse(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    private String lanUrl() {
        String ip = device == null ? "" : device.localIp;
        if (ip == null || ip.isEmpty() || "0.0.0.0".equals(ip)) return "";
        int port = manifest == null ? 5666 : manifest.webuiPort;
        return "http://" + ip + ":" + port;
    }

    private void showLanUrl() {
        final String url = lanUrl();
        if (url.isEmpty()) {
            lanView.setVisibility(View.GONE);
            return;
        }
        lanView.setText("局域网 IP：" + hostOf(url) + "（点击复制 IP）");
        lanView.setVisibility(View.VISIBLE);
        lanView.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            String ip = hostOf(url);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fnOS IP", ip));
            Toast.makeText(this, "已复制 IP " + ip, Toast.LENGTH_SHORT).show();
        });
    }

    /** 复制一段文本到剪贴板并提示。 */
    private void copyText(String label, String value) {
        if (value == null || value.isEmpty()) {
            Toast.makeText(this, "没有可复制的" + label, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fnOS " + label, value));
        Toast.makeText(this, label + "已复制：" + value, Toast.LENGTH_SHORT).show();
    }

    /** 一键复制给其他设备登录用的完整信息：地址 + 账号 + 密码。 */
    private void copyLoginInfo() {
        String url = lanUrl();
        if (url.isEmpty()) url = "http://127.0.0.1:5666";
        String text = "飞牛 fnOS 登录信息\n"
                + "地址：" + url + "\n"
                + "账号：" + Prefs.user(this) + "\n"
                + "密码：" + Prefs.pass(this);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fnOS 登录信息", text));
        Toast.makeText(this, "登录信息已复制，可粘贴发给其他设备", Toast.LENGTH_LONG).show();
    }

    /** 用滑动平均估算下载剩余时间；刚开始样本不足时给出占位提示 */
    private String estimateEta(long downloaded, long total) {
        if (total <= 0 || downloaded <= 0) return "";
        if (downloaded >= total) return "已完成";
        long now = System.currentTimeMillis();
        if (dlLastTime == 0) {
            dlLastTime = now;
            dlLastBytes = downloaded;
            return "正在估算剩余时间…";
        }
        long dt = now - dlLastTime;
        if (dt < 1000) return dlEta;
        double inst = (downloaded - dlLastBytes) * 1000.0 / dt;
        if (inst < 0) inst = 0;
        dlRate = dlRate <= 0 ? inst : dlRate * 0.7 + inst * 0.3;
        dlLastTime = now;
        dlLastBytes = downloaded;
        if (dlRate < 1024) {
            dlEta = "网络较慢，剩余时间待估…";
            return dlEta;
        }
        long rem = (long) ((total - downloaded) / dlRate);
        if (rem < 1) rem = 1;
        if (rem >= 3600) dlEta = "剩余约 " + (rem / 3600) + " 小时 " + ((rem % 3600) / 60) + " 分";
        else if (rem >= 60) dlEta = "剩余约 " + (rem / 60) + " 分 " + (rem % 60) + " 秒";
        else dlEta = "剩余约 " + rem + " 秒";
        return dlEta;
    }

    /** 已安装后调整存储空间容量：更新卷声明并重启元数据桥，容量立即生效。 */
    private void applyQuota(int gb) {
        setStatus("正在把存储空间上限调整为 " + gb + " GB…", ACCENT);
        new Thread(() -> {
            String r = LocalBuilder.applyQuota(this, gb);
            FnLog.i(this, "调整存储空间：" + r);
            ui.post(() -> {
                Toast.makeText(this, r, Toast.LENGTH_LONG).show();
                setStatus(done ? "fnOS 已安装 · 点击进入后台  ›" : "准备就绪，点下方按钮开始安装", OK);
            });
        }).start();
    }

    private void pickLocalPackage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_LOCAL);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOCAL && resultCode == RESULT_OK && data != null && data.getData() != null) {
            startInstall(data.getData());
        }
    }

    private void startInstall(Uri local) {
        if (device == null || !device.isEligibleDevice() || busy) return;
        final String user = userEdit.getText().toString().trim();
        String pwd = passEdit.getText().toString();
        if (user.isEmpty()) {
            Toast.makeText(this, "请填写用户名", Toast.LENGTH_SHORT).show();
            return;
        }
        if (pwd.length() < 6) {
            Toast.makeText(this, "密码至少 6 位", Toast.LENGTH_SHORT).show();
            return;
        }
        Prefs.save(this, user, pwd);
        FnLog.i(this, "开始安装 fnOS，账户=" + user);

        busy = true;
        dlLastTime = 0;
        dlLastBytes = 0;
        dlRate = 0;
        dlEta = "";
        setMainEnabled(false);
        btnLocal.setEnabled(false);
                progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);

        // 首次安装把通知和保活一并拉起
        if (Build.VERSION.SDK_INT >= 33) askNotify();
        Prefs.setKeepAlive(this, true);
        FnService.start(this);

        final Manifest m = resolveManifest(manifest);
        manifest = m;
        final DeviceInfo d = device;
        final Manifest active = m;
        final Uri source = local;
        new Thread(() -> {
            try {
                ui.post(() -> setStatus("正在准备 fnOS " + active.fnosVersion + "…", ACCENT));
                File localFile = null;
                if (source != null) localFile = copyLocal(source);
                final File pkg = localFile;
                String result = LocalBuilder.build(this, d, active, pkg,
                        (name, downloaded, total) -> ui.post(() -> {
                            int pct = total > 0 ? (int) (downloaded * 100 / total) : 0;
                            progress.setProgress(pct);
                            String eta = estimateEta(downloaded, total);
                            setStatus("正在下载 fnOS · " + pct + "%　"
                                    + downloaded / (1024 * 1024) + " / "
                                    + (total > 0 ? total / (1024 * 1024) : "?") + " MiB"
                                    + (eta.isEmpty() ? "" : "　" + eta), ACCENT);
                        }),
                        (index, text) -> ui.post(() -> {
                            setStatus(text, ACCENT);
                            progress.setProgress(Math.max(0, Math.min(100, index * 20)));
                        }));
                FnLog.i(this, result);
                // 容器里 postgres/trims/nginx 逐个起来要几十秒，先把页面打开会只看到“连接被拒绝”，
                // 这里等 5666 真正监听上（最多 3 分钟）再进 WebUI；等不到也照样放行，WebUI 里会继续自动重试。
                final Manifest readyM = active;
                boolean ready = LocalBuilder.waitWebUiReady(readyM.webuiPort, 180000,
                        (index, text) -> ui.post(() -> setStatus(text, ACCENT)));
                FnLog.i(this, ready ? "飞牛后台 5666 已就绪" : "等待飞牛后台超时，转入自动重试");
                ui.post(() -> {
                    busy = false;
                    done = true;
                    progress.setVisibility(View.GONE);
                    refreshDone();
                    if (!autoOpened) {
                        autoOpened = true;
                        openWebUi(true);
                    }
                });
            } catch (Exception e) {
                FnLog.e(this, "安装未完成：" + e);
                ui.post(() -> {
                    busy = false;
                    progress.setVisibility(View.GONE);
                    setStatus("安装未完成：" + shortMsg(e), WARN);
                    refreshDone();
                });
            }
        }).start();
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return e.getClass().getSimpleName();
        return m.length() > 60 ? m.substring(0, 60) + "…" : m;
    }

    private File copyLocal(Uri uri) throws Exception {
        File dir = new File(getFilesDir(), "fnos/cache");
        dir.mkdirs();
        File out = new File(dir, "local-rootfs.tgz");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream os = new FileOutputStream(out, false)) {
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                total += n;
                if (total % (8 * 1024 * 1024) < 65536) {
                    final long copied = total;
                    ui.post(() -> setStatus("正在导入本地系统包 · " + copied / (1024 * 1024) + " MiB", ACCENT));
                }
            }
        }
        return out;
    }

    private Manifest resolveManifest(Manifest base) {
        if (base == null || base.remoteManifest.isEmpty()) return base;
        try {
            Manifest fresh = Manifest.fetch(base.remoteManifest);
            if (!fresh.components.isEmpty()) return fresh;
        } catch (Exception e) {
            FnLog.w(this, "在线清单暂不可达，使用内置清单");
        }
        return base;
    }

    private void openWebUi(boolean auto) {
        int port = manifest == null ? 5666 : manifest.webuiPort;
        String ip = device == null ? "" : device.localIp;
        if (ip == null || ip.isEmpty() || "0.0.0.0".equals(ip)) ip = "127.0.0.1";
        String url = "http://" + ip + ":" + port;
        FnLog.i(this, "打开后台 " + url);
        try {
            Intent intent = new Intent(this, WebUiActivity.class);
            intent.putExtra(WebUiActivity.EXTRA_URL, url);
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
                Toast.makeText(this, "请手动打开 " + url, Toast.LENGTH_LONG).show();
            }
        }
    }
}
