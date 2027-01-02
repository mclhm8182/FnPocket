package com.fnpocket.installer;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 全屏内嵌飞牛 fnOS 后台，点一下即进，无需跳出到浏览器 */
public class WebUiActivity extends Activity {
    public static final String EXTRA_URL = "url";
    private static final int MP = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WC = LinearLayout.LayoutParams.WRAP_CONTENT;

    private WebView web;
    private ProgressBar bar;
    private android.widget.FrameLayout frame;
    private View offline;
    private android.widget.TextView offlineTitle;
    private android.widget.TextView offlineDetail;
    private android.widget.TextView retryBtn;
    private ProgressBar waitBar;
    private android.widget.TextView waitHint;
    private String currentUrl = "http://127.0.0.1:5666";
    private boolean night = false;
    private int C_BG, C_CARD, C_PANEL, C_STROKE, C_TITLE, C_SUB, C_HINT, C_PROGRESS, C_LINK, C_DIVIDER, C_FAB;
    private boolean offlineShown = false;
    private volatile boolean backendReady = false;
    private int probeOk = 0;
    private boolean loadFailed = false;
    private long lastErrorAt = 0;
    private int waitedSec = 0;
    private int restartTries = 0;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable layoutFab;
    private View fabView;
    private android.widget.LinearLayout offlineCard;
    private final Runnable retryTask = new Runnable() {
        @Override
        public void run() {
            if (!offlineShown || isFinishing()) return;
            waitedSec++;
            updateOfflineText();
            if (!backendReady && restartTries < 5 && waitedSec % 8 == 0) {
                // 容器可能被杀或没起来：后台探一次，真没进程就按现有脚本重新拉起；
                // 连续 5 次都拉不起来就停手，改为提示看日志
                new Thread(() -> {
                    if (LocalBuilder.isContainerRunning(WebUiActivity.this)) return;
                    restartTries++;
                    FnLog.w(WebUiActivity.this, "探测到 fnOS 容器未运行，尝试重新拉起（第 " + restartTries + " 次）");
                    LocalBuilder.startContainerOnly(WebUiActivity.this);
                }).start();
            }
            // 只在后端真正能返回 200 非空响应时才让 WebView 加载，避免加载中反复闪现
            // Chromium 的“网页无法打开 / ERR_EMPTY_RESPONSE”错误页
            if (!backendReady) new Thread(WebUiActivity.this::probeBackend).start();
            handler.postDelayed(this, 1500);
        }
    };

    /** 轻量探测 5666 是否真正就绪；就绪后才切回 WebView，期间等待层始终盖住页面 */
    private void probeBackend() {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:5666/").openConnection();
            c.setConnectTimeout(800);
            c.setReadTimeout(1200);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] buf = new byte[64];
            int n = in == null ? 0 : in.read(buf);
            c.disconnect();
            if (code == 200 && n > 0) {
                // 连续两次探测都成功才认为后端稳定，避免服务刚起又抖一下导致加载失败
                if (++probeOk >= 2) {
                    backendReady = true;
                    handler.post(() -> {
                        if (isFinishing() || web == null) return;
                        loadFailed = false;
                        web.loadUrl(currentUrl);
                        // 仍由不透明等待层盖住，直到 onPageFinished 确认页面真的加载成功才显示 WebView
                    });
                }
            } else {
                probeOk = 0;
            }
        } catch (Exception ignored) {
            probeOk = 0;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("飞牛 fnOS");
        applyTheme();
        // 网络切换后重新把手机当前 DNS 写进容器，保证域名解析跟着走
        LocalBuilder.syncDns(this);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(3)));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#1D4ED8")));

        WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " FnPocket/" + BuildConfig.VERSION_NAME);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                v.loadUrl(url);
                return true;
            }

            @Override
            public void onReceivedError(WebView v, android.webkit.WebResourceRequest req,
                                        android.webkit.WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    loadFailed = true;
                    backendReady = false;
                    probeOk = 0;
                    showOffline();
                    v.post(() -> {
                        if (web == null) return;
                        web.setVisibility(View.INVISIBLE);
                        web.loadUrl("about:blank");
                    });
                }
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                if (android.os.Build.VERSION.SDK_INT < 23) showOffline();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                // about:blank 的完成回调不代表后端就绪；失败页也不能把等待层藏掉
                if (url == null || !url.startsWith("http")) return;
                if (loadFailed) return;
                web.setVisibility(View.VISIBLE);
                hideOffline();
                // 首次进入是 /system 初始化向导（填设备名/管理员/密码），之后是 /login，
                // 都用安装前设定的账户密码自动填好并往下走，省去手输
                if (url != null && url.contains("/system")) {
                    fillWizard(v);
                } else {
                    fillAccount(v);
                }
                v.postDelayed(() -> {
                    if (url != null && url.contains("/system")) fillWizard(v); else fillAccount(v);
                }, 1500);
                v.postDelayed(() -> {
                    if (url != null && url.contains("/system")) fillWizard(v); else fillAccount(v);
                }, 4000);
                applySafeArea(v);
                v.postDelayed(() -> applySafeArea(v), 1500);
                v.postDelayed(() -> applySafeArea(v), 4000);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int progress) {
                bar.setProgress(progress);
                bar.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
            }
        });

        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.addView(bar);
        root.addView(web, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // WebView 全屏后仍保留一个悬浮“设置”入口：点开可返回 FnPocket 外壳设置（存储/权限/账号/日志），
        // 不用退到桌面或杀进程；这也是系统之外随时可进的后台面板。
        frame = new android.widget.FrameLayout(this);
        frame.addView(root, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        android.widget.TextView fab = new android.widget.TextView(this);
        fab.setText("设置");
        fab.setTextSize(12);
        fab.setTextColor(Color.WHITE);
        fab.setGravity(android.view.Gravity.CENTER);
        fab.setSingleLine(true);
        fab.setPadding(dp(6), dp(4), dp(6), dp(4));
        android.graphics.drawable.GradientDrawable fabBg = new android.graphics.drawable.GradientDrawable();
        fabBg.setColor(C_FAB);
        fabBg.setCornerRadius(dp(16));
        fab.setBackground(fabBg);
        fab.setElevation(dp(4));
        fab.setOnClickListener(v -> showShellMenu());
        final int fabW = dp(48), fabH = dp(32);
        android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(fabW, fabH);
        final android.widget.FrameLayout.LayoutParams fabLp = flp;
        final android.content.SharedPreferences sp = getSharedPreferences("fnpocket_ui", MODE_PRIVATE);
        final int spacing = dp(10);
        // 上边界取真实状态栏高度（不盖住状态栏），下边界只留很小的安全边距，
        // 否则按钮被钉在离屏幕下缘 56dp 处，左下角/右下角都拖不到。
        int sbId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        final int topInset = sbId > 0 ? getResources().getDimensionPixelSize(sbId) : dp(24);
        layoutFab = () -> {
            if (frame.getWidth() <= 0 || frame.getHeight() <= 0) return;
            boolean right = sp.getBoolean("fab_right", true);
            float yr = sp.getFloat("fab_y_ratio", 0.72f);
            int minY = topInset;
            int maxY = Math.max(minY, frame.getHeight() - fabH - fabBottomInset());
            int y = Math.max(minY, Math.min(maxY,
                    Math.round(minY + yr * (maxY - minY))));
            int maxX = Math.max(spacing, frame.getWidth() - fabW - spacing);
            int x = right ? maxX : spacing;
            fabLp.leftMargin = x;
            fabLp.topMargin = y;
            fab.setLayoutParams(fabLp);
        };
        final float[] down = new float[2];
        final int[] start = new int[2];
        final boolean[] moved = new boolean[1];
        fab.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                down[0] = ev.getRawX(); down[1] = ev.getRawY();
                start[0] = fabLp.leftMargin; start[1] = fabLp.topMargin;
                moved[0] = false;
            } else if (action == android.view.MotionEvent.ACTION_MOVE) {
                int dx = Math.round(ev.getRawX() - down[0]);
                int dy = Math.round(ev.getRawY() - down[1]);
                if (Math.abs(dx) > 6 || Math.abs(dy) > 6) moved[0] = true;
                int maxX = Math.max(spacing, frame.getWidth() - fabW - spacing);
                int maxY = Math.max(topInset, frame.getHeight() - fabH - fabBottomInset());
                fabLp.leftMargin = Math.max(spacing, Math.min(maxX, start[0] + dx));
                fabLp.topMargin = Math.max(topInset, Math.min(maxY, start[1] + dy));
                v.setLayoutParams(fabLp);
            } else if (action == android.view.MotionEvent.ACTION_UP) {
                if (moved[0]) {
                    // 松手自动贴左/右边，纵向比例按当前画布归一化保存，横竖屏切换都可见
                    boolean right = (fabLp.leftMargin + fabW / 2f) >= frame.getWidth() / 2f;
                    int minY = topInset;
                    int maxY = Math.max(minY, frame.getHeight() - fabH - fabBottomInset());
                    float yr = maxY > minY ? (fabLp.topMargin - minY) / (float) (maxY - minY) : 0f;
                    sp.edit().putBoolean("fab_right", right).putFloat("fab_y_ratio", yr).apply();
                    layoutFab.run();
                } else {
                    showShellMenu();
                }
            }
            return true;
        });
        // 横竖屏/窗口尺寸变化后强制按新画布重算，避免按钮保留上一屏的绝对坐标跑到屏幕外。
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) layoutFab.run();
        });
        fabView = fab;
        // 等待页底部已有「查看日志 / 返回设置」，悬浮设置入口等真实页面出现后再显示
        fab.setVisibility(View.GONE);
        fab.post(layoutFab);
        buildOfflineView();
        frame.addView(fab, flp);
        setContentView(frame);
        // 边缘到边缘：状态栏透明，WebView 直接铺到屏幕顶端，
        // fnOS 壁纸从 y=0 连续延伸，不再出现纯色状态栏与页面之间的硬分界线。
        {
            android.view.Window w = getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            } else {
                android.view.View decor = w.getDecorView();
                int flags = decor.getSystemUiVisibility()
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                decor.setSystemUiVisibility(flags
                        & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            }
        }

        String u = getIntent().getStringExtra(EXTRA_URL);
        if (u == null || u.isEmpty()) u = "http://127.0.0.1:5666";
        final String url = u;
        currentUrl = url;
        // 冷启动立即在后台拉起容器，不等离线页的 8 秒重试周期；用户锁屏/切走也不影响
        new Thread(() -> {
            if (!LocalBuilder.isContainerRunning(WebUiActivity.this)) {
                FnLog.i(WebUiActivity.this, "正在后台拉起 fnOS 容器…");
                LocalBuilder.startContainerOnly(WebUiActivity.this);
            }
        }).start();

        final int chrome = chromeVersion(s.getUserAgentString());
        if (chrome > 0 && chrome < 80) {
            // fnOS 1.2 的前端用了可选链等语法，Chromium 80 以下解析不了，页面会一直卡在加载图上
            new android.app.AlertDialog.Builder(this)
                    .setTitle("WebView 内核偏旧")
                    .setMessage("当前 Android System WebView 为 Chromium " + chrome
                            + "，fnOS 1.2 的后台页面需要 Chromium 80 以上。\n\n"
                            + "可以到应用商店更新「Android System WebView」，或者改用系统浏览器打开：\n" + url)
                    .setPositiveButton("试着加载", (d, w) -> new Thread(WebUiActivity.this::probeBackend).start())
                    .setNeutralButton("用浏览器打开", (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(
                                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                        } catch (Exception ignored) {
                        }
                        finish();
                    })
                    .setNegativeButton("取消", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
        } else {
            // 后端就绪前先停在空白页，由等待层显示进度；就绪后再 probeBackend 里加载真实地址，
            // 这样 Chromium 永远不会渲染“网页无法打开”错误页
            web.setVisibility(View.INVISIBLE);
            web.loadUrl("about:blank");
            showOffline();
            new Thread(WebUiActivity.this::probeBackend).start();
        }
    }

    private void applyTheme() {
        night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        C_BG = Color.parseColor(night ? "#0F172A" : "#F4F7FB");
        C_CARD = Color.parseColor(night ? "#1E293B" : "#FFFFFF");
        C_PANEL = Color.parseColor(night ? "#0B1220" : "#E8EDF4");
        C_STROKE = Color.parseColor(night ? "#334155" : "#E6ECF3");
        C_TITLE = Color.parseColor(night ? "#F8FAFC" : "#0F172A");
        C_SUB = Color.parseColor(night ? "#94A3B8" : "#64748B");
        C_HINT = Color.parseColor(night ? "#64748B" : "#94A3B8");
        C_PROGRESS = Color.parseColor(night ? "#60A5FA" : "#2563EB");
        C_LINK = Color.parseColor(night ? "#CBD5E1" : "#475569");
        C_DIVIDER = Color.parseColor(night ? "#334155" : "#CBD5E1");
        C_FAB = Color.parseColor(night ? "#2563EB" : "#1D4ED8");
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    /**
     * WebView 已铺到状态栏底下，这里把页面内容顶部让出状态栏高度：
     * 壁纸/背景继续占满整屏，顶部悬浮工具条不会被状态栏图标压住；
     * 再加一层很淡的渐变遮罩保证白色状态栏图标在浅色壁纸上仍可读。
     */
    private void applySafeArea(WebView v) {
        // CSS 用的是 dp（CSS px），而 status_bar_height 返回物理像素，必须除以 density
        final float density = getResources().getDisplayMetrics().density;
        final int h = Math.round(statusBarHeight() / density);
        // 底部系统导航区（全面屏手势条 / 三键导航），转成 CSS px 给网页用
        final int nav = Math.round(fabBottomInset() / density);
        String js = "(function(){var h=" + h + ",nav=" + nav + ";"
                + "var st=document.getElementById('fnpocket-safe-style');"
                + "if(!st){st=document.createElement('style');st.id='fnpocket-safe-style';document.head.appendChild(st);}"
                + "st.textContent='"
                + "html{--fnpocket-sb:'+h+'px!important;--fnpocket-nav:'+nav+'px!important;}"
                + "body,#app{padding-top:'+h+'px!important;box-sizing:border-box!important;}"
                + "#root>div>div.absolute.inset-0{top:-'+h+'px!important;height:calc(100% + '+h+'px)!important;}"
                + "#fnpocket-sb-scrim{position:fixed!important;top:0!important;left:0!important;right:0!important;"
                + "height:'+h+'px!important;background:linear-gradient(180deg,rgba(0,0,0,.20),rgba(0,0,0,0))!important;"
                + "pointer-events:none!important;z-index:2147483000!important;}"
                // 桌面左侧应用栏是 fixed inset-y-0，默认从 y=0 起，会盖住安卓状态栏的时间
                + "div[class~=\"inset-y-0\"][class~=\"left-0\"]{top:'+h+'px!important;bottom:'+nav+'px!important;}"
                + "div[class~=\"inset-y-0\"][class~=\"left-0\"]>div[class~=\"py-4\"]{padding-top:0!important;padding-bottom:0!important;}"
                + "div[class~=\"inset-y-0\"][class~=\"left-0\"] div[class~=\"py-3\"]{padding-top:4px!important;padding-bottom:4px!important;}';"
                + "var sc=document.getElementById('fnpocket-sb-scrim');"
                + "if(!sc){sc=document.createElement('div');sc.id='fnpocket-sb-scrim';document.body.appendChild(sc);}"
                + "function enableTouchDrag(doc){if(!doc||doc.__fnpocketDrag)return;doc.__fnpocketDrag=true;"
                + "doc.addEventListener('touchstart',function(e){var h=e.target&&e.target.closest&&e.target.closest('.trim-ui__app-layout--header');"
                + "if(!h||e.touches.length!==1)return;var t=e.touches[0];doc.__fnDragEl=h;"
                + "h.dispatchEvent(new MouseEvent('mousedown',{bubbles:true,cancelable:true,clientX:t.clientX,clientY:t.clientY,button:0,buttons:1}));},{passive:false});"
                + "doc.addEventListener('touchmove',function(e){var h=doc.__fnDragEl;if(!h||e.touches.length!==1)return;"
                + "var t=e.touches[0];e.preventDefault();"
                + "h.dispatchEvent(new MouseEvent('mousemove',{bubbles:true,cancelable:true,clientX:t.clientX,clientY:t.clientY,button:0,buttons:1}));},{passive:false});"
                + "doc.addEventListener('touchend',function(e){var h=doc.__fnDragEl;if(!h)return;doc.__fnDragEl=null;"
                + "var t=e.changedTouches[0]||{clientX:0,clientY:0};"
                + "h.dispatchEvent(new MouseEvent('mouseup',{bubbles:true,cancelable:true,clientX:t.clientX,clientY:t.clientY,button:0,buttons:0}));},{passive:false});}"
                + "function fitDoc(doc){if(!doc||!doc.head)return;enableTouchDrag(doc);"
                + "var rs=doc.getElementById('fnpocket-responsive');"
                + "if(!rs){rs=doc.createElement('style');rs.id='fnpocket-responsive';doc.head.appendChild(rs);}"
                + "rs.textContent='"
                // fnOS 的应用窗口默认写死 1100x640 并定位在 (150,100)，竖屏手机上大部分内容在屏幕外；
                // 强制缩放到左侧桌面导航右侧的可见区域
                // 不用 !important 锁死 left/top，否则 fnOS 窗口标题栏拖动会被 CSS 覆盖，
                // 导致最小化/关闭按钮留在屏幕外无法点击
                // 通过 fnOS 自己的 CSS 变量给默认窗口赋视口尺寸，不用 width/height !important，
                // 这样点“最大化”时 fnOS 自己的全屏尺寸仍能生效
                + ".trim-ui__app-layout--window.trim-ui__app-layout--window{"
                + "--app-window-default-width:calc(100vw - 74px)!important;"
                + "--app-window-default-height:calc(100vh - '+(h+nav)+'px)!important;"
                + "max-width:calc(100vw - 8px)!important;max-height:calc(100vh - '+(h+nav)+'px)!important;"
                + "border-radius:8px!important;}"
                + ".base-TabPanel-root{min-width:0!important;}"
                // 通用：系统设置/应用中心/下载等窗口的 220px 竖排菜单收窄，避免把内容挤成竖排字
                + ".trim-ui__app-layout--body-active .base-TabsList-vertical{width:112px!important;padding:0 4px!important;}"
                + ".trim-ui__app-layout--body-active .base-Tab-root{font-size:11px!important;white-space:nowrap!important;}"
                // 文件管理 220px 竖排菜单在窄屏下挤压内容区，收成 44px 图标栏
                + ".trim-os__app-layout--files-container .base-Tabs-vertical>.flex.flex-col.pt-2{width:44px!important;flex-shrink:0!important;}"
                + ".trim-os__app-layout--files-container .base-TabsList-vertical{width:44px!important;padding:0 2px!important;}"
                + ".trim-os__app-layout--files-container .base-Tab-root>div{display:none!important;}"
                + ".trim-os__app-layout--files-container .base-Tab-root{padding:4px!important;}"
                // 下载中心等独立 iframe 应用也有 220px 固定侧栏，收窄避免挤出操作按钮
                + "div[class*=\"w-[220px]\"]{width:108px!important;flex-shrink:0!important;}"
                + "div[class*=\"w-[220px]\"] *{white-space:nowrap!important;font-size:11px!important;}"
                // 桌面图标原生 144x120/52px, 侧栏只有 25px; 手机横屏网格仅 719x392,
                // 16 个格子放不下会显示不全。收小格子与图标，四行即可容下全部。
                + "[class~=\"h-[120px]\"][class~=\"w-[144px]\"]{width:96px!important;height:84px!important;padding-top:10px!important;gap:4px!important;}"
                + "[class~=\"h-[120px]\"][class~=\"w-[144px]\"] [class~=\"size-[52px]\"]{width:36px!important;height:36px!important;}"
                + "[class~=\"h-[120px]\"][class~=\"w-[144px]\"] [class~=\"!h-[52px]\"]{height:36px!important;width:36px!important;}"
                + "[class~=\"h-[120px]\"][class~=\"w-[144px]\"] [class~=\"max-w-[128px]\"]{font-size:11px!important;}"
                // 右上角网速/CPU/运存条原本挂在 top-[17px] 再叠 6px padding,
                // 落在 y=51; 贴到状态栏下缘(容器 y=28)避免压住下面的应用。
                + "[class~=\"top-[17px]\"][class~=\"right-[14px]\"]{top:2px!important;}"
                + "[class~=\"top-[17px]\"][class~=\"right-[14px]\"]>div{padding-top:0!important;}';"
                + "}"
                + "fitDoc(document);"
                + "function fitFrames(){[].slice.call(document.querySelectorAll('iframe')).forEach(function(f){"
                + "try{f.addEventListener('load',function(){fitDoc(f.contentDocument);fitFrames();});"
                + "fitDoc(f.contentDocument);}catch(e){}});}"
                + "fitFrames();"
                // 窗口拖拽/缩小后必须留出可点的部分，不能整个钻进状态栏、手势条或屏幕边缘
                + "function clampWindows(){try{var pad=12,bot="+nav+",minv=88,sb="+h+";"
                + "var W=window.innerWidth,H=window.innerHeight;"
                + "var ws=document.querySelectorAll('.trim-ui__app-layout--window');"
                + "for(var i=0;i<ws.length;i++){var w=ws[i],r=w.getBoundingClientRect();"
                + "if(!r.width||!r.height)continue;"
                + "var p=w.offsetParent?w.offsetParent.getBoundingClientRect():{left:0,top:0};"
                + "var minL=pad,maxL=W-pad-minv,minT=sb,maxT=H-bot-minv;"
                + "var vl=Math.max(minL,Math.min(maxL,r.left)),vt=Math.max(minT,Math.min(maxT,r.top));"
                + "if(Math.abs(vl-r.left)>1||Math.abs(vt-r.top)>1){"
                + "w.style.left=(vl-p.left)+'px';w.style.top=(vt-p.top)+'px';}}}catch(e){}}"
                + "if(!window.__fnpocketClamp){window.__fnpocketClamp=true;"
                + "setInterval(clampWindows,1500);"
                + "document.addEventListener('mouseup',function(){setTimeout(clampWindows,60);},true);"
                + "document.addEventListener('touchend',function(){setTimeout(clampWindows,120);},true);"
                + "window.addEventListener('resize',clampWindows);}"
                + "clampWindows();"
                + "if(!window.__fnpocketFitObserver){window.__fnpocketFitObserver=new MutationObserver(fitFrames);"
                + "window.__fnpocketFitObserver.observe(document.body,{childList:true,subtree:true});}"
                // Semi Image 首次请求失败后不会自行重试(naturalWidth=0/opacity=0),
                // 在手机弱负载下侧载应用图标常卡成白色占位; 本机 WebView 内补几次重试。
                + "(function(){function fix(){var a=document.querySelectorAll('[data-desktop-item-id] img');"
                + "for(var i=0;i<a.length;i++){var im=a[i];if(im.complete&&im.naturalWidth===0){"
                + "var k=+(im.getAttribute('data-fnretry')||0);if(k<3){"
                + "im.setAttribute('data-fnretry',k+1);"
                + "var s=(im.getAttribute('data-src')||im.getAttribute('src')||'').split('?')[0];"
                + "if(s){im.src=s+'?fnretry='+Date.now();}}}}}"
                + "if(document.body){new MutationObserver(fix).observe(document.body,{childList:true,subtree:true});}"
                // 安装完成前端不会重拉 getEntryList, 桌面图标不自动出现(要手动刷新)。
                // 轮询已安装列表, 变多时克隆现有格子补进桌面网格, 不刷新整页。
                + "(function(){var last=-1;function add(list){var all=document.querySelectorAll('[data-desktop-item-id]');"
                + "if(!all.length)return;var grid=all[0].parentElement,tpl=all[0];"
                + "list.forEach(function(it){var id='entry:fnpocket:'+it[0];"
                + "if(grid.querySelector('[data-desktop-item-id=\"'+id+'\"]'))return;"
                + "var c=tpl.cloneNode(true);c.setAttribute('data-desktop-item-id',id);"
                + "c.querySelectorAll('img').forEach(function(im){im.src='/app-center-static/icon/'+it[0]+'/icon_256.png?size=256';"
                + "im.setAttribute('alt',it[1]);im.style.opacity='1';});"
                + "var t=[...c.querySelectorAll('*')].filter(function(x){return x.children.length===0&&x.getAttribute('class')&&x.getAttribute('class').indexOf('line-clamp')>=0;})[0];"
                + "if(t)t.textContent=it[1];grid.appendChild(c);});}"
                + "setInterval(function(){fetch('/app-center/v1/app/installed?language=zh-CN').then(function(r){return r.json()}).then(function(d){"
                + "var a=(d.data&&d.data.list||[]).map(function(x){return [x.appName,x.name]});"
                + "if(last>=0&&a.length>last)add(a);last=a.length;}).catch(function(){});},3000);})();"
                + "var n=0;var iv=setInterval(function(){fix();if(++n>24)clearInterval(iv);},3000);setTimeout(fix,1500);})();"
                + "})();";
        try {
            v.evaluateJavascript(js, null);
        } catch (Exception ignored) {
        }
    }

    /** 只填空着的输入框：用户名填第一个文本框，所有密码框填同一个密码。 */
    private void fillAccount(WebView v) {
        String user = Prefs.user(this);
        String pass = Prefs.pass(this);
        String js = "(function(){var u=" + org.json.JSONObject.quote(user)
                + ",p=" + org.json.JSONObject.quote(pass) + ";"
                + "function f(el,val){try{var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "if(d&&d.set)d.set.call(el,val);else el.value=val;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}}"
                + "var ins=[].slice.call(document.querySelectorAll('input'));"
                + "var vis=ins.filter(function(i){return i.offsetParent!==null&&['checkbox','radio','hidden','submit','button'].indexOf(i.type)<0;});"
                + "var txt=vis.filter(function(i){return i.type==='text'||i.type==='email'||i.type==='tel'||!i.type;});"
                + "var pwd=vis.filter(function(i){return i.type==='password';});"
                + "if(txt.length&&!txt[0].value)f(txt[0],u);"
                + "pwd.forEach(function(i){if(!i.value)f(i,p);});"
                + "var filled=txt.length&&txt[0].value&&pwd.length&&pwd.every(function(i){return !!i.value;});"
                + "if(filled&&!window.__fnLoginClicked){"
                + "var clickLogin=function(){var bs=[].slice.call(document.querySelectorAll('button'));"
                + "var b=bs.filter(function(x){return x.offsetParent!==null&&!x.disabled&&/^(登录|登 ?录|立即登录)$/.test((x.innerText||'').replace(/\\s+/g,' ').trim());})[0];"
                + "if(!b)return;if(window.__fnLoginClicked)return;window.__fnLoginClicked=true;b.click();};"
                + "setTimeout(clickLogin,1200);}"
                + "})();";
        try {
            v.evaluateJavascript(js, null);
        } catch (Exception ignored) {
        }
    }

    /**
     * 首次进入的 /system 初始化向导：第一栏设备名称、第二栏管理员用户名、两个密码框，
     * 勾选协议后自动点“开始 NAS 之旅”/“进入 fnOS”，让用户装完就直接落到登录页。
     */
    private void fillWizard(WebView v) {
        String user = Prefs.user(this);
        String pass = Prefs.pass(this);
        String dev = Prefs.deviceName(this);
        String js = "(function(){var u=" + org.json.JSONObject.quote(user)
                + ",p=" + org.json.JSONObject.quote(pass) + ",d=" + org.json.JSONObject.quote(dev) + ";"
                + "function f(el,val){try{var k=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "if(k&&k.set)k.set.call(el,val);else el.value=val;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}}"
                + "function clickNext(){var bs=[].slice.call(document.querySelectorAll('button'));"
                + "var b=bs.filter(function(x){return x.offsetParent!==null&&!x.disabled&&/(开始|进入|完成|下一步)/.test((x.innerText||'').trim());})[0];"
                + "if(!b)return;var now=Date.now();if(now-(window.__fnClickAt||0)<6000)return;window.__fnClickAt=now;b.click();}"
                + "var vs=[].slice.call(document.querySelectorAll('input')).filter(function(i){return i.offsetParent!==null&&['checkbox','radio','hidden','submit','button'].indexOf(i.type)<0;});"
                + "var txt=vs.filter(function(i){return i.type==='text'||i.type==='email'||i.type==='tel'||!i.type;});"
                + "var pwd=vs.filter(function(i){return i.type==='password';});"
                + "if(txt.length===0){if(/(开始|进入)/.test(document.body.innerText||''))clickNext();return;}"
                + "if(txt[0]&&!txt[0].value)f(txt[0],d);"
                + "if(txt[1]&&!txt[1].value)f(txt[1],u);"
                + "pwd.forEach(function(i){if(!i.value)f(i,p);});"
                + "[].slice.call(document.querySelectorAll('input[type=checkbox]')).forEach(function(c){if(!c.checked)c.click();});"
                + "if(txt.length>1&&txt[0].value&&txt[1].value&&pwd.length&&pwd.every(function(i){return !!i.value;})){setTimeout(clickNext,900);}"
                + "})();";
        try {
            v.evaluateJavascript(js, null);
        } catch (Exception ignored) {
        }
    }

    /** 后端未就绪时的启动页：干净的启动卡片，WebView 加载成功前完全隐藏，绝不露错误页 */
    private void buildOfflineView() {
        android.widget.FrameLayout frameRoot = new android.widget.FrameLayout(this);
        frameRoot.setBackgroundColor(C_BG);
        frameRoot.setClickable(true);

        android.widget.LinearLayout card = new android.widget.LinearLayout(this);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(C_CARD);
        cardBg.setCornerRadius(dp(20));
        card.setBackground(cardBg);
        card.setElevation(dp(2));
        int padX = dp(28);
        card.setPadding(padX, dp(32), padX, dp(30));
        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        int side = dp(28);
        cardLp.setMargins(side, 0, side, 0);
        offlineCard = card;
        frameRoot.addView(card, cardLp);
        applyOfflineOrientation();

        android.widget.FrameLayout badge = new android.widget.FrameLayout(this);
        android.graphics.drawable.GradientDrawable iconBg = new android.graphics.drawable.GradientDrawable();
        iconBg.setColor(Color.parseColor("#1D4ED8"));
        iconBg.setCornerRadius(dp(16));
        badge.setBackground(iconBg);
        android.widget.ImageView iconFg = new android.widget.ImageView(this);
        iconFg.setImageResource(R.mipmap.ic_launcher_foreground);
        iconFg.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        badge.addView(iconFg, new android.widget.FrameLayout.LayoutParams(MP, MP));
        android.widget.LinearLayout.LayoutParams badgeLp = new android.widget.LinearLayout.LayoutParams(dp(48), dp(48));
        badgeLp.bottomMargin = dp(14);
        card.addView(badge, badgeLp);

        offlineTitle = new android.widget.TextView(this);
        offlineTitle.setText("正在启动飞牛后台");
        offlineTitle.setTextSize(19);
        offlineTitle.setTextColor(C_TITLE);
        offlineTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        offlineTitle.setGravity(android.view.Gravity.CENTER);
        card.addView(offlineTitle);

        offlineDetail = new android.widget.TextView(this);
        offlineDetail.setTextSize(13);
        offlineDetail.setTextColor(C_SUB);
        offlineDetail.setGravity(android.view.Gravity.CENTER);
        offlineDetail.setLineSpacing(0, 1.4f);
        offlineDetail.setPadding(0, dp(10), 0, dp(22));
        card.addView(offlineDetail);

        waitBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        waitBar.setIndeterminate(true);
        android.widget.LinearLayout.LayoutParams barLp = new android.widget.LinearLayout.LayoutParams(dp(220), dp(4));
        barLp.bottomMargin = dp(14);
        waitBar.setProgressTintList(android.content.res.ColorStateList.valueOf(C_PROGRESS));
        card.addView(waitBar, barLp);

        waitHint = new android.widget.TextView(this);
        waitHint.setTextSize(12);
        waitHint.setTextColor(C_HINT);
        waitHint.setGravity(android.view.Gravity.CENTER);
        card.addView(waitHint);

        retryBtn = linkButton("重新启动");
        retryBtn.setVisibility(View.GONE);
        retryBtn.setOnClickListener(v -> {
            waitedSec = 0;
            restartTries = 0;
            backendReady = false;
            probeOk = 0;
            loadFailed = false;
            handler.removeCallbacks(retryTask);
            handler.postDelayed(retryTask, 1500);
            updateOfflineText();
            new Thread(WebUiActivity.this::probeBackend).start();
        });
        android.widget.LinearLayout.LayoutParams retryLp = new android.widget.LinearLayout.LayoutParams(
                dp(180), android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        retryLp.topMargin = dp(16);
        retryBtn.setLayoutParams(retryLp);
        card.addView(retryBtn);

        android.widget.LinearLayout actions = new android.widget.LinearLayout(this);
        actions.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        actions.setGravity(android.view.Gravity.CENTER);
        // 两个等宽的同款圆角矩形卡片，与主界面/日志页的次级操作一致，不用竖线分隔
        android.widget.TextView log = linkButton("查看日志");
        android.widget.TextView back = linkButton("返回设置");
        log.setOnClickListener(v -> startActivity(new android.content.Intent(this, LogActivity.class)));
        back.setOnClickListener(v -> finish());
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        blp.rightMargin = dp(6);
        android.widget.LinearLayout.LayoutParams blp2 = new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        blp2.leftMargin = dp(6);
        actions.addView(log, blp);
        actions.addView(back, blp2);
        android.widget.FrameLayout.LayoutParams footLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        footLp.leftMargin = dp(28);
        footLp.rightMargin = dp(28);
        // 横屏下启动卡片是居中的，底部按钮要贴到系统导航区上沿，避免与卡片重叠
        footLp.bottomMargin = Math.max(dp(4), fabBottomInset());
        frameRoot.addView(actions, footLp);

        offline = frameRoot;
        offline.setVisibility(View.GONE);
        frame.addView(offline, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    }

    /** 横屏高度小：收窄启动卡片上下内边距，给底部两个按钮留出可见间隔。 */
    private void applyOfflineOrientation() {
        if (offlineCard == null) return;
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int px = dp(28);
        offlineCard.setPadding(px, land ? dp(16) : dp(32), px, land ? dp(16) : dp(30));
        offlineCard.requestLayout();
    }

    private android.graphics.drawable.Drawable badgeBg() {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(Color.parseColor("#2563EB"));
        d.setCornerRadius(dp(14));
        return d;
    }

    private android.widget.TextView linkButton(String text) {
        android.widget.TextView t = new android.widget.TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(C_TITLE);
        t.setTypeface(android.graphics.Typeface.DEFAULT);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(8), dp(12), dp(8), dp(12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        // 用比页面背景略深一档的填充色勾边界，不用 elevation：系统光源会把
        // 底部圆角 View 的投影裁成偏左下的弧边，看起来像灰色毛边。
        bg.setColor(C_PANEL);
        bg.setCornerRadius(dp(18));
        t.setBackground(bg);
        t.setClickable(true);
        return t;
    }

    private void updateOfflineText() {
        if (offlineDetail == null) return;
        boolean failed = restartTries >= 5;
        if (failed) {
            offlineTitle.setText("启动遇到问题");
            offlineDetail.setText("已连续重启 " + restartTries + " 次仍未就绪，可查看日志或重新启动。");
            waitBar.setVisibility(View.GONE);
            waitHint.setVisibility(View.GONE);
            retryBtn.setVisibility(View.VISIBLE);
            String err = LocalBuilder.lastContainerError(this);
            if (err != null && !err.isEmpty()) waitHint.setText(err);
        } else {
            offlineTitle.setText("正在启动飞牛后台");
            offlineDetail.setText("正在恢复后台服务，通常需要 30–90 秒");
            waitBar.setVisibility(View.VISIBLE);
            waitHint.setVisibility(View.VISIBLE);
            retryBtn.setVisibility(View.GONE);
            waitHint.setText("已等待 " + waitedSec + " 秒 · 可锁屏或切到其他应用");
        }
    }

    /** 离线提示页是白底：状态栏改为同色 + 深色图标，避免白色图标看不见、也避免硬分界 */
    private void setOfflineStatusBar(boolean on) {
        android.view.Window w = getWindow();
        w.setStatusBarColor(on ? C_BG : Color.TRANSPARENT);
        android.view.View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        boolean lightIcons = on && !night;
        flags = lightIcons ? (flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                : (flags & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        decor.setSystemUiVisibility(flags);
    }

    private void showOffline() {
        if (offline == null) return;
        setOfflineStatusBar(true);
        lastErrorAt = android.os.SystemClock.uptimeMillis();
        if (!offlineShown) {
            offlineShown = true;
            waitedSec = 0;
            restartTries = 0;
            offline.setVisibility(View.VISIBLE);
            if (fabView != null) fabView.setVisibility(View.GONE);
            updateOfflineText();
            handler.removeCallbacks(retryTask);
            handler.postDelayed(retryTask, 1500);
        }
    }

    private void hideOffline() {
        setOfflineStatusBar(false);
        if (offline != null) offline.setVisibility(View.GONE);
        if (fabView != null) fabView.setVisibility(View.VISIBLE);
        if (offlineShown) {
            offlineShown = false;
            handler.removeCallbacks(retryTask);
        }
    }

    /** 外壳菜单：四个与主界面同款的独立圆角矩形卡片，无标题、无分割线 */
    private void showShellMenu() {
        final android.app.Dialog sheet = new android.app.Dialog(this,
                night ? android.R.style.Theme_DeviceDefault_Dialog_NoActionBar
                      : android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(10), dp(10), dp(10));
        android.graphics.drawable.GradientDrawable panel = new android.graphics.drawable.GradientDrawable();
        panel.setColor(C_PANEL);
        panel.setCornerRadius(dp(22));
        box.setBackground(panel);

        final String[] items = {"返回 FnPocket 设置", "刷新页面", "复制局域网地址", "查看运行日志"};
        final Runnable[] acts = {
            this::finish,
            () -> { if (web != null) web.reload(); },
            this::copyLanUrl,
            () -> startActivity(new android.content.Intent(this, LogActivity.class))
        };
        for (int i = 0; i < items.length; i++) {
            final Runnable act = acts[i];
            android.widget.TextView item = new android.widget.TextView(this);
            item.setText(items[i]);
            item.setTextSize(15);
            item.setTypeface(android.graphics.Typeface.DEFAULT);
            item.setTextColor(C_TITLE);
            item.setGravity(android.view.Gravity.CENTER_VERTICAL);
            item.setPadding(dp(20), dp(16), dp(20), dp(16));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(C_CARD);
            bg.setCornerRadius(dp(16));
            item.setBackground(bg);
            item.setOnClickListener(v -> { sheet.dismiss(); act.run(); });
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(MP, WC);
            if (i > 0) lp.topMargin = dp(8);
            box.addView(item, lp);
        }
        sheet.setContentView(box);
        android.view.Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = dp(324);
            lp.gravity = android.view.Gravity.CENTER;
            lp.y = 0;
            w.setAttributes(lp);
        }
        sheet.show();
    }

    private void copyLanUrl() {
        try {
            String u = getIntent().getStringExtra(EXTRA_URL);
            if (u == null || u.isEmpty()) u = web != null ? web.getUrl() : null;
            if (u == null || u.isEmpty()) u = "http://127.0.0.1:5666";
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("fnOS", u));
            android.widget.Toast.makeText(this, "已复制 " + u, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    private static int chromeVersion(String ua) {
        try {
            Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(ua == null ? "" : ua);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** 底部系统导航区（全面屏手势条 / 三键导航）高度，按钮不能压到它上面。 */
    private int fabBottomInset() {
        int nav = 0;
        if (frame != null) {
            android.view.WindowInsets wi = frame.getRootWindowInsets();
            if (wi != null) nav = wi.getSystemWindowInsetBottom();
        }
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        int dimen = id > 0 ? getResources().getDimensionPixelSize(id) : 0;
        return Math.max(dp(8), Math.max(nav, dimen)) + dp(4);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyTheme();
        if (frame != null && layoutFab != null) frame.post(layoutFab);
        applyOfflineOrientation();
        if (web != null) applySafeArea(web);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(retryTask);
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
