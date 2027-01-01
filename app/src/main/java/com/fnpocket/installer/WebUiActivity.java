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
    private android.widget.Button retryBtn;
    private ProgressBar waitBar;
    private android.widget.TextView waitHint;
    private String currentUrl = "http://127.0.0.1:5666";
    private boolean night = false;
    private int C_BG, C_CARD, C_STROKE, C_TITLE, C_SUB, C_HINT, C_PROGRESS, C_LINK, C_DIVIDER, C_FAB;
    private boolean offlineShown = false;
    private volatile boolean backendReady = false;
    private int probeOk = 0;
    private boolean loadFailed = false;
    private long lastErrorAt = 0;
    private int waitedSec = 0;
    private int restartTries = 0;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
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
        fab.setPadding(dp(12), dp(7), dp(12), dp(7));
        android.graphics.drawable.GradientDrawable fabBg = new android.graphics.drawable.GradientDrawable();
        fabBg.setColor(C_FAB);
        fabBg.setCornerRadius(dp(18));
        fab.setBackground(fabBg);
        fab.setElevation(dp(4));
        fab.setOnClickListener(v -> showShellMenu());
        android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        android.content.SharedPreferences sp = getSharedPreferences("fnpocket_ui", MODE_PRIVATE);
        final int spacing = dp(10);
        int initX = sp.getInt("fab_x", -1), initY = sp.getInt("fab_y", -1);
        if (initX < 0 || initY < 0) {
            initX = Integer.MAX_VALUE / 2; // 标记首次：贴右下角
            initY = Integer.MAX_VALUE / 2;
        }
        flp.leftMargin = initX;
        flp.topMargin = initY;
        frame.addView(fab, flp);
        final android.widget.FrameLayout.LayoutParams fabLp = flp;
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
                int maxX = frame.getWidth() - fab.getWidth() - spacing;
                int maxY = frame.getHeight() - fab.getHeight() - dp(48);
                fabLp.leftMargin = Math.max(spacing, Math.min(maxX, start[0] + dx));
                fabLp.topMargin = Math.max(dp(48), Math.min(maxY, start[1] + dy));
                v.setLayoutParams(fabLp);
            } else if (action == android.view.MotionEvent.ACTION_UP) {
                if (moved[0]) {
                    sp.edit().putInt("fab_x", fabLp.leftMargin).putInt("fab_y", fabLp.topMargin).apply();
                } else {
                    // 首次位置仅在第一次布局后贴右下角
                    if (start[0] == Integer.MAX_VALUE / 2) {
                        fabLp.leftMargin = frame.getWidth() - fab.getWidth() - spacing;
                        fabLp.topMargin = frame.getHeight() - fab.getHeight() - dp(56);
                        v.setLayoutParams(fabLp);
                        sp.edit().putInt("fab_x", fabLp.leftMargin).putInt("fab_y", fabLp.topMargin).apply();
                    }
                    showShellMenu();
                }
            }
            return true;
        });
        fab.post(() -> {
            // 横竖屏切换后画布宽高变化：把记忆位置钳制回可见区域，避免横屏坐标在竖屏下跑出屏幕
            int maxX = Math.max(spacing, frame.getWidth() - fab.getWidth() - spacing);
            int maxY = Math.max(dp(48), frame.getHeight() - fab.getHeight() - dp(56));
            int x = fabLp.leftMargin == Integer.MAX_VALUE / 2
                    ? maxX : Math.max(spacing, Math.min(maxX, fabLp.leftMargin));
            int y = fabLp.topMargin == Integer.MAX_VALUE / 2
                    ? maxY : Math.max(dp(48), Math.min(maxY, fabLp.topMargin));
            if (x != fabLp.leftMargin || y != fabLp.topMargin) {
                fabLp.leftMargin = x;
                fabLp.topMargin = y;
                fab.setLayoutParams(fabLp);
                sp.edit().putInt("fab_x", x).putInt("fab_y", y).apply();
            }
        });
        buildOfflineView();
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
        final int h = Math.round(statusBarHeight() / getResources().getDisplayMetrics().density);
        String js = "(function(){var h=" + h + ";"
                + "var st=document.getElementById('fnpocket-safe-style');"
                + "if(!st){st=document.createElement('style');st.id='fnpocket-safe-style';document.head.appendChild(st);}"
                + "st.textContent='"
                + "html{--fnpocket-sb:'+h+'px!important;}"
                + "body,#app{padding-top:'+h+'px!important;box-sizing:border-box!important;}"
                + "#root>div>div.absolute.inset-0{top:-'+h+'px!important;height:calc(100% + '+h+'px)!important;}"
                + "#fnpocket-sb-scrim{position:fixed!important;top:0!important;left:0!important;right:0!important;"
                + "height:'+h+'px!important;background:linear-gradient(180deg,rgba(0,0,0,.20),rgba(0,0,0,0))!important;"
                + "pointer-events:none!important;z-index:2147483000!important;}';"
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
                + ".trim-ui__app-layout--window{--app-window-default-width:calc(100vw - 74px);"
                + "--app-window-default-height:calc(100vh - 82px);max-width:none!important;"
                + "max-height:none!important;border-radius:8px!important;}"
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
                + "div[class*=\"w-[220px]\"] *{white-space:nowrap!important;font-size:11px!important;}';"
                + "}"
                + "fitDoc(document);"
                + "function fitFrames(){[].slice.call(document.querySelectorAll('iframe')).forEach(function(f){"
                + "try{f.addEventListener('load',function(){fitDoc(f.contentDocument);fitFrames();});"
                + "fitDoc(f.contentDocument);}catch(e){}});}"
                + "fitFrames();"
                + "if(!window.__fnpocketFitObserver){window.__fnpocketFitObserver=new MutationObserver(fitFrames);"
                + "window.__fnpocketFitObserver.observe(document.body,{childList:true,subtree:true});}"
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
        cardBg.setColor(Color.WHITE);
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
        frameRoot.addView(card, cardLp);

        android.widget.FrameLayout badge = new android.widget.FrameLayout(this);
        android.graphics.drawable.GradientDrawable iconBg = new android.graphics.drawable.GradientDrawable();
        iconBg.setColor(Color.parseColor("#1D4ED8"));
        iconBg.setCornerRadius(dp(16));
        badge.setBackground(iconBg);
        android.widget.ImageView iconFg = new android.widget.ImageView(this);
        iconFg.setImageResource(R.mipmap.ic_launcher_foreground);
        iconFg.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        badge.addView(iconFg, new android.widget.FrameLayout.LayoutParams(MP, MP));
        android.widget.LinearLayout.LayoutParams badgeLp = new android.widget.LinearLayout.LayoutParams(dp(56), dp(56));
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

        retryBtn = new android.widget.Button(this);
        retryBtn.setText("重新启动");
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
        android.widget.TextView log = linkButton("查看日志");
        android.widget.TextView back = linkButton("返回设置");
        log.setOnClickListener(v -> startActivity(new android.content.Intent(this, LogActivity.class)));
        back.setOnClickListener(v -> finish());
        actions.addView(log);
        View divider = new View(this);
        divider.setBackgroundColor(C_DIVIDER);
        actions.addView(divider, new android.widget.LinearLayout.LayoutParams(dp(1), dp(16)));
        actions.addView(back);
        android.widget.FrameLayout.LayoutParams footLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        footLp.bottomMargin = dp(36);
        frameRoot.addView(actions, footLp);

        offline = frameRoot;
        offline.setVisibility(View.GONE);
        frame.addView(offline, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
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
        t.setTextSize(13);
        t.setTextColor(C_LINK);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(20), dp(10), dp(20), dp(10));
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
            offlineDetail.setText("初始化数据库与服务，首次约需 30–90 秒");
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
            updateOfflineText();
            handler.removeCallbacks(retryTask);
            handler.postDelayed(retryTask, 1500);
        }
    }

    private void hideOffline() {
        setOfflineStatusBar(false);
        if (offline != null) offline.setVisibility(View.GONE);
        if (offlineShown) {
            offlineShown = false;
            handler.removeCallbacks(retryTask);
        }
    }

    /** 外壳菜单：无标题、圆角底部面板，四项等距排列 + 细分割线 */
    private void showShellMenu() {
        final android.app.Dialog sheet = new android.app.Dialog(this,
                night ? android.R.style.Theme_DeviceDefault_Dialog_NoActionBar
                      : android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(20));
        box.setBackground(bg);
        box.setPadding(dp(6), dp(8), dp(6), dp(8));

        final String[] items = {"返回 FnPocket 设置", "刷新页面", "复制局域网地址", "查看运行日志"};
        final Runnable[] acts = {
            this::finish,
            () -> { if (web != null) web.reload(); },
            this::copyLanUrl,
            () -> startActivity(new android.content.Intent(this, LogActivity.class))
        };
        for (int i = 0; i < items.length; i++) {
            final Runnable act = acts[i];
            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(15), dp(18), dp(15));
            android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();
            dot.setColor(Color.parseColor(night ? "#60A5FA" : "#2563EB"));
            dot.setCornerRadius(dp(4));
            View mark = new View(this);
            mark.setBackground(dot);
            row.addView(mark, new android.widget.LinearLayout.LayoutParams(dp(8), dp(8)));
            android.widget.TextView label = new android.widget.TextView(this);
            label.setText(items[i]);
            label.setTextSize(15);
            label.setTextColor(C_TITLE);
            android.widget.LinearLayout.LayoutParams llp = new android.widget.LinearLayout.LayoutParams(WC, WC);
            llp.leftMargin = dp(14);
            row.addView(label, llp);
            row.setOnClickListener(v -> { sheet.dismiss(); act.run(); });
            box.addView(row, new android.widget.LinearLayout.LayoutParams(MP, WC));
            if (i < items.length - 1) {
                View sep = new View(this);
                sep.setBackgroundColor(C_STROKE);
                android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(
                        MP, dp(1));
                slp.leftMargin = dp(40);
                box.addView(sep, slp);
            }
        }
        sheet.setContentView(box);
        android.view.Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = dp(310);
            lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            lp.y = dp(76);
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

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(retryTask);
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
