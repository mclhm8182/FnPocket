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
            public void onPageFinished(WebView v, String url) {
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
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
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
        setContentView(frame);

        String u = getIntent().getStringExtra(EXTRA_URL);
        if (u == null || u.isEmpty()) u = "http://127.0.0.1:5666";
        final String url = u;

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
                + "pwd.forEach(function(i){if(!i.value)f(i,p);});})();";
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
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
