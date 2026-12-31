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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 全屏内嵌飞牛 fnOS 后台，点一下即进，无需跳出到浏览器 */
public class WebUiActivity extends Activity {
    public static final String EXTRA_URL = "url";

    private WebView web;
    private ProgressBar bar;
    private android.widget.FrameLayout frame;
    private View offline;
    private android.widget.TextView offlineDetail;
    private String currentUrl = "http://127.0.0.1:5666";
    private boolean offlineShown = false;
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
            if (restartTries < 5 && waitedSec % 8 == 0) {
                // 容器可能被杀或没起来：后台探一次，真没进程就按现有脚本重新拉起；
                // 连续 5 次都拉不起来就停手，避免每 6 秒反复 nohup 刷屏，改为提示看日志
                new Thread(() -> {
                    if (LocalBuilder.isContainerRunning(WebUiActivity.this)) return;
                    restartTries++;
                    FnLog.w(WebUiActivity.this, "探测到 fnOS 容器未运行，尝试重新拉起（第 " + restartTries + " 次）");
                    LocalBuilder.startContainerOnly(WebUiActivity.this);
                }).start();
            }
            if (web != null) web.loadUrl(currentUrl);
            handler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("飞牛 fnOS");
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
                if (req != null && req.isForMainFrame()) showOffline();
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                if (android.os.Build.VERSION.SDK_INT < 23) showOffline();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                // 失败页也会回调 onPageFinished，紧跟在 onReceivedError 之后，不能把刚弹的启动中提示又藏掉
                if (offlineShown && android.os.SystemClock.uptimeMillis() - lastErrorAt < 1500) return;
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
        fabBg.setColor(0xCC1D4ED8);
        fabBg.setCornerRadius(dp(18));
        fab.setBackground(fabBg);
        fab.setElevation(dp(4));
        fab.setOnClickListener(v -> showShellMenu());
        android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.END | android.view.Gravity.BOTTOM);
        flp.rightMargin = dp(10);
        flp.bottomMargin = dp(56);
        frame.addView(fab, flp);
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

        final int chrome = chromeVersion(s.getUserAgentString());
        if (chrome > 0 && chrome < 80) {
            // fnOS 1.2 的前端用了可选链等语法，Chromium 80 以下解析不了，页面会一直卡在加载图上
            new android.app.AlertDialog.Builder(this)
                    .setTitle("WebView 内核偏旧")
                    .setMessage("当前 Android System WebView 为 Chromium " + chrome
                            + "，fnOS 1.2 的后台页面需要 Chromium 80 以上。\n\n"
                            + "可以到应用商店更新「Android System WebView」，或者改用系统浏览器打开：\n" + url)
                    .setPositiveButton("试着加载", (d, w) -> web.loadUrl(url))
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
            web.loadUrl(url);
        }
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
                + "function fitDoc(doc){if(!doc||!doc.head)return;"
                + "var rs=doc.getElementById('fnpocket-responsive');"
                + "if(!rs){rs=doc.createElement('style');rs.id='fnpocket-responsive';doc.head.appendChild(rs);}"
                + "rs.textContent='"
                // fnOS 的应用窗口默认写死 1100x640 并定位在 (150,100)，竖屏手机上大部分内容在屏幕外；
                // 强制缩放到左侧桌面导航右侧的可见区域
                + ".trim-ui__app-layout--window{left:70px!important;top:78px!important;"
                + "width:calc(100vw - 74px)!important;height:calc(100vh - 82px)!important;"
                + "max-width:none!important;max-height:none!important;border-radius:8px!important;}"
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

    /** 连不上 5666 时的覆盖层：说明还在启动、自动重试，并给手动入口，不把裸 ERR_CONNECTION_REFUSED 丢给用户 */
    private void buildOfflineView() {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setBackgroundColor(Color.WHITE);
        box.setPadding(dp(24), dp(24), dp(24), dp(24));
        box.setClickable(true);

        android.widget.TextView title = new android.widget.TextView(this);
        title.setText("飞牛后台正在启动");
        title.setTextSize(20);
        title.setTextColor(Color.parseColor("#111827"));
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setGravity(android.view.Gravity.CENTER);
        box.addView(title);

        offlineDetail = new android.widget.TextView(this);
        offlineDetail.setTextSize(13);
        offlineDetail.setTextColor(Color.parseColor("#6B7280"));
        offlineDetail.setGravity(android.view.Gravity.CENTER);
        offlineDetail.setLineSpacing(0, 1.35f);
        offlineDetail.setPadding(0, dp(12), 0, dp(18));
        box.addView(offlineDetail);

        android.widget.Button retry = new android.widget.Button(this);
        retry.setText("立即重试");
        retry.setOnClickListener(v -> {
            waitedSec = 0;
            restartTries = 0;
            handler.removeCallbacks(retryTask);
            handler.postDelayed(retryTask, 1500);
            updateOfflineText();
            if (web != null) web.loadUrl(currentUrl);
        });
        box.addView(retry);

        android.widget.Button log = new android.widget.Button(this);
        log.setText("查看运行日志");
        log.setOnClickListener(v -> startActivity(new android.content.Intent(this, LogActivity.class)));
        box.addView(log);

        android.widget.Button back = new android.widget.Button(this);
        back.setText("返回 FnPocket 设置");
        back.setOnClickListener(v -> finish());
        box.addView(back);

        offline = box;
        offline.setVisibility(View.GONE);
        frame.addView(offline, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void updateOfflineText() {
        if (offlineDetail == null) return;
        String err = LocalBuilder.lastContainerError(this);
        String base = "第一次启动要初始化数据库和各项服务，通常需要 30~90 秒。\n"
                + "已等待 " + waitedSec + " 秒，正在自动重试；容器若已退出会自动重新拉起。";
        if (restartTries >= 5) {
            base += "\n已连续重启 " + restartTries + " 次仍未成功，已停止自动重启，请查看运行日志并导出反馈。";
        }
        if (err != null && !err.isEmpty()) {
            base += "\n\n最近一次容器报错：\n" + err;
        } else {
            base += "\n如果一直停在这里，可点“查看运行日志”看卡在哪一步。";
        }
        offlineDetail.setText(base);
    }

    /** 离线提示页是白底：状态栏改为同色 + 深色图标，避免白色图标看不见、也避免硬分界 */
    private void setOfflineStatusBar(boolean on) {
        android.view.Window w = getWindow();
        w.setStatusBarColor(on ? Color.WHITE : Color.TRANSPARENT);
        android.view.View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        flags = on ? (flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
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

    /** 外壳菜单：返回 FnPocket 设置、刷新页面、复制局域网地址、查看日志。 */
    private void showShellMenu() {
        final String[] items = {"返回 FnPocket 设置（存储 · 权限 · 账号）", "刷新页面", "复制局域网地址", "查看运行日志"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("FnPocket")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            finish();
                            break;
                        case 1:
                            if (web != null) web.reload();
                            break;
                        case 2:
                            copyLanUrl();
                            break;
                        case 3:
                            startActivity(new android.content.Intent(this, LogActivity.class));
                            break;
                    }
                })
                .show();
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
