package io.github.lazy.connect;

import android.app.*;
import android.os.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ConnectActivity extends Activity implements Protocol.Ui {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final String DSH = "io.github.lazy.dsh.connectpreview";
    private static final int BLUE = 0xff335bdf, GREEN = 0xff087558, RED = 0xffb43434;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private boolean zh, night, ready;
    private int ink, muted, card, paper;
    private TextView state, info, badge, key, detail, timer;
    private Button action, cancel;
    private Protocol session;
    private long until;
    private String stage = "idle";

    private LinearLayout body, routes, controls;
    private TextView desc, foot, limits;
    private Button usb, wifi;
    private SurfaceView viewfinder;
    private QrReader scanner;
    private boolean wireless=true;
    private ControlPanel panel;
    private final Handler scanClock=new Handler(Looper.getMainLooper());

    String lang(String cn, String en) { return zh ? cn : en; }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!DSH.equals(getCallingPackage())
                || getPackageManager().checkSignatures(getPackageName(), DSH) != PackageManager.SIGNATURE_MATCH
                || getIntent().getData() != null || getIntent().getExtras() != null) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 31) getWindow().setHideOverlayWindows(true);
        Configuration cfg = getResources().getConfiguration();
        zh = "zh".equals(cfg.getLocales().get(0).getLanguage());
        night = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        ink = night ? 0xfff4f6fa : 0xff16243e;
        muted = night ? 0xffb0bfd5 : 0xff566781;
        paper = night ? 0xff0f1628 : 0xfff2f5fb;
        card = night ? 0xff19233a : Color.WHITE;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(paper);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars=insets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                if (panel!=null) panel.keyboardInsets(insets.isVisible(WindowInsets.Type.ime()));
            } else {
                v.setPadding(0,insets.getSystemWindowInsetTop(),0,insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        body = column(scroll, 22);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(header, full());
        TextView back = label(header, lang("‹  返回", "‹  Back"), 16, ink, true);
        back.setMinHeight(dp(46));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v -> finish());
        TextView logo = label(header, "DSH  /  LINK", 13, night ? 0xff97b6ff : BLUE, true);
        logo.setGravity(Gravity.END);
        logo.setLetterSpacing(0.11f);
        header.updateViewLayout(logo, new LinearLayout.LayoutParams(0, -2, 1));
        TextView title = label(body, lang("连接电脑", "Connect to PC"), 30, ink, true);
        gap(title, 18);
        desc = label(body, "", 15, muted, false);
        gap(desc, 5);

        routes = new LinearLayout(this);
        body.addView(routes, full()); gap(routes,16);
        usb=button(routes); wifi=button(routes);
        usb.setText("USB"); wifi.setText(lang("局域网","LAN · Wi-Fi"));
        for (Button b:new Button[]{usb,wifi}) {
            var lp=new LinearLayout.LayoutParams(0,-2,1);
            lp.setMargins(dp(2),0,dp(2),0);
            routes.updateViewLayout(b,lp);
            b.setOnClickListener(v->{ if (session==null && scanner==null) {wireless=v==wifi; render("idle","","",0);} });
        }
        LinearLayout panel = column(body, 20);
        gap(panel, 23);
        panel.setBackground(round(card, 24));
        badge = label(panel, "", 13, BLUE, true);
        badge.setPadding(dp(12), dp(6), dp(12), dp(6));
        state = label(panel, "", 23, ink, true);
        gap(state, 15);
        info = label(panel, "", 15, muted, false);
        gap(info, 9);
        key = label(panel, "", 31, ink, true);
        key.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        key.setLetterSpacing(0.08f);
        key.setGravity(Gravity.CENTER);
        key.setPadding(0,dp(14),0,dp(14));
        key.setBackground(round(night ? 0xff26375b : 0xffeaf0ff, 14));
        panel.updateViewLayout(key, full());
        gap(key, 16);
        timer = label(panel, "", 14, muted, true);
        gap(timer, 11);
        detail = label(panel, "", 12, muted, false);
        gap(detail, 8);
        viewfinder = null;
        controls=column(body,0);
        action = button(body);
        gap(action, 22);
        cancel = button(body);
        gap(cancel, 9);
        foot = label(body, lang("仅连接状态", "Status only"), 14, ink, true);
        gap(foot, 22);
        limits = label(body, lang("不传输画面、声音或文件。切到后台或锁屏会断开，重新连接需双方再次确认。",
                "No screen, audio or files are shared. Leaving this screen ends the session. Both devices must approve each connection."), 14, muted, false);
        gap(limits, 6);
        action.setOnClickListener(v -> {
            if (!foreground()) return;
            if (session == null) {
                if (!wireless) begin(null);
                else if (checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.CAMERA},73);
                else scan();
            } else if ("verify".equals(stage) && Protocol.now() < until) {
                session.confirm();
                render("waiting", "", detail.getTag().toString(), until);
            } else if ("active".equals(stage)) end("stopped");
        });
        cancel.setOnClickListener(v -> end("stopped"));
        setContentView(scroll);
        render("idle", "", "", 0);
    }

    @Override public void onRequestPermissionsResult(int request,String[] names,int[] results) {
        super.onRequestPermissionsResult(request,names,results);
        if (request==73 && session==null && wireless) {
            if (results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED)
                desc.postDelayed(()->{ if (foreground() && wireless && scanner==null && session==null) scan(); },300);
            else render("camera_error","","",0);
        }
    }

    private void begin(Lan lan) {
        session=new Protocol(this,lan);
        render("pair","","",Protocol.now()+(lan==null?Protocol.PAIR_MS:13_000));
        worker.execute(session);
    }

    private void scan() {
        render("scan","","",0);
        viewfinder=new SurfaceView(this);
        scanner=new QrReader(viewfinder,raw->{
            closeCamera();
            if (!foreground() || raw.isEmpty()) { render("camera_error","","",0); return; }
            try { begin(new Lan(getSystemService(android.net.ConnectivityManager.class),raw)); }
            catch (Exception invalid) { render("network_error","","",0); }
        });
        controls.addView(viewfinder,-1,dp(300));
        scanClock.postDelayed(()->end("expired"),Protocol.PAIR_MS);
    }
    private void closeCamera() {
        scanClock.removeCallbacksAndMessages(null);
        if (scanner!=null) { scanner.close(); scanner=null; }
        if (viewfinder!=null) { controls.removeView(viewfinder); viewfinder=null; }
    }
    boolean live(Protocol p) {
        return session==p && foreground() && "active".equals(stage) && Protocol.now()<until;
    }
    @Override public void picture(Protocol p,String handle,String result,byte[] data,int width,int height) {
        runOnUiThread(()->{ if (panel!=null && live(p)) panel.show(handle,result,data,width,height); });
    }

    private boolean foreground() {
        return ready && hasWindowFocus() && !isFinishing() && !isDestroyed()
                && getSystemService(PowerManager.class).isInteractive()
                && !getSystemService(KeyguardManager.class).isDeviceLocked();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int mask = MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        if ((event.getFlags() & mask) != 0) { if (session != null || scanner!=null) end("stopped"); return true; }
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onResume() { super.onResume(); ready = true; }
    @Override protected void onPause() {
        ready = false;
        if (session != null || scanner!=null) end("stopped");
        super.onPause();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && (session != null || scanner!=null)) end("stopped");
    }

    private void end(String why) {
        closeCamera();
        if (panel!=null) {panel.stop(); controls.removeView(panel); panel=null;}
        Protocol prior = session;
        session = null;
        if (prior != null) prior.stop();
        render(why, "", "", 0);
    }

    @Override public void update(Protocol source, String status, String code, String host, long deadline) {
        runOnUiThread(() -> {
            if (source != session) return;
            if (!foreground() || Protocol.now() >= deadline) { end("expired"); return; }
            render(status, code, host, deadline);
        });
    }

    @Override public void finished(Protocol source, String reason) {
        runOnUiThread(() -> {
            if (source == session) end(reason);
        });
    }

    private void tick() {
        if (session == null) return;
        long left = until - Protocol.now();
        if (left <= 0 || !foreground()) { end("expired"); return; }
        long seconds = (left + 999) / 1000;
        timer.setText(lang("剩余  ", "Remaining  ") + String.format(Locale.ROOT,"%02d:%02d", seconds / 60, seconds % 60));
        clock.postDelayed(this::tick, Math.min(500, left));
    }

    private void render(String status, String code, String host, long deadline) {
        clock.removeCallbacksAndMessages(null);
        stage = status;
        until = deadline;
        boolean active = "active".equals(status), verify = "verify".equals(status);
        boolean issue = status.endsWith("_error") || "denied".equals(status) || "expired".equals(status);
        int accent = active ? GREEN : issue ? RED : BLUE;
        badge.setBackground(round((accent & 0xffffff) | (night ? 0x44000000 : 0x16000000), 16));
        badge.setTextColor(night ? active ? 0xff7ce9bc : issue ? 0xffffb2ac : 0xffa5c4ff : accent);
        badge.setText(active ? lang("●  已连接", "●  Connected") : session != null ?
                lang("●  正在配对", "●  Pairing") : lang("○  未连接", "○  Disconnected"));
        key.setVisibility(verify ? View.VISIBLE : View.GONE);
        key.setText(code);
        detail.setVisibility(host.isEmpty() ? View.GONE : View.VISIBLE);
        detail.setText("Windows  ·  " + host);
        detail.setTag(host);
        timer.setVisibility(session != null ? View.VISIBLE : View.GONE);
        action.setVisibility(session == null || verify || active ? View.VISIBLE : View.GONE);
        action.setText(verify ? lang("两端一致，确认连接", "Codes match · Confirm") :
                active ? lang("断开连接", "Disconnect") : "idle".equals(status) ?
                lang("开始配对", "Start pairing") : lang("重新配对", "Pair again"));
        action.setTextColor(Color.WHITE);
        action.setBackground(round(active ? RED : BLUE, 16));
        cancel.setVisibility(session != null && !active ? View.VISIBLE : View.GONE);
        cancel.setText(lang("取消", "Cancel"));
        cancel.setTextColor(ink);
        cancel.setBackground(round(card, 16));
        switch (status) {
            case "idle":
                lines("准备连接", "Ready to pair", "用数据线连接电脑，允许 USB 调试。在电脑上打开 DSH Link，点击「开始配对」。",
                        "Use a USB data cable and authorize USB debugging. Open DSH Link on Windows and select Start pairing."); break;
            case "pair":
                lines("正在等待电脑", "Waiting for PC", "请在 Windows 端点击「开始配对」，并保持此页面打开。",
                        "Select Start pairing on Windows. Keep this page open."); break;
            case "tls":
                lines("正在核验身份", "Checking identity", "正在验证双方本次连接的证书。", "Verifying both temporary certificates."); break;
            case "verify":
                lines("核对两端的代码", "Compare both codes", "只在电脑也显示以下代码时确认。", "Confirm only if this code also appears on the PC."); break;
            case "waiting":
                lines("等待电脑确认", "Waiting for approval", "手机已确认，请在电脑上选择「允许连接」。", "Confirm on Windows to finish pairing."); break;
            case "active":
                lines("Windows 已连接", "Windows connected", "双端已确认。可以在任一端断开。", "Both devices approved. Disconnect on either device."); break;
            case "remote_stop":
                lines("电脑已断开", "PC disconnected", "本次授权已结束。", "This session has ended."); break;
            case "denied":
                lines("电脑已拒绝", "PC declined", "本次请求已结束。", "This request has ended."); break;
            case "expired":
                lines("连接已超时", "Time expired", "请检查电脑端是否就绪，再重新配对。", "Check the PC and start a new pairing."); break;
            case "tls_error":
                lines("身份核验失败", "Verification failed", "请核对两端的时间和安装包版本，再重新配对。", "Check the clocks and app versions, then try again."); break;
            case "pair_error":
                lines("配对未完成", "Pairing failed", "检查 USB 调试授权和 Windows 端状态。", "Check USB debugging and the Windows app."); break;
            case "pending_error": case "active_error":
                lines("连接已中断", "Connection lost", "请检查数据线或电脑端状态。需重新配对。", "Check the cable and the Windows app. Pair again to reconnect."); break;
            default:
                lines("本机已断开", "Disconnected locally", "本机已停止会话。电脑端会在断线或心跳超时后关闭连接。", "The PC ends its session on disconnect or heartbeat timeout.");
        }
        boolean scanning=status.equals("scan");
        if (active && session!=null && session.mode>0) {
            body.removeView(action);
            body.addView(action,body.indexOfChild(controls),full());
            action.setMinHeight(dp(46));
        } else if (body.indexOfChild(action)<body.indexOfChild(controls)) {
            body.removeView(action);
            body.addView(action,body.indexOfChild(controls)+1,full());
            gap(action,16);
        }
        int mode=session==null?0:session.mode;
        desc.setText(wireless?lang("局域网  /  Wi-Fi · 扫码配对","LAN  /  Wi-Fi · Scan to pair"):lang("通过 USB 与 Windows 配对","Pair with Windows over USB"));
        routes.setVisibility(session==null && !scanning ? View.VISIBLE:View.GONE);
        for (Button b:new Button[]{usb,wifi}) {
            boolean selected=wireless==(b==wifi);
            b.setBackground(round(selected?BLUE:card,14)); b.setTextColor(selected?Color.WHITE:ink);
        }
        if (wireless && session==null && !scanning) action.setText(lang("扫描电脑二维码","Scan PC code"));
        if (scanning) {
            lines("对准电脑二维码","Scan the PC code","请在 5 分钟内扫码，然后用 3 分钟核对代码。","Scan within 5 minutes. You then have 3 minutes to confirm.");
            action.setVisibility(View.GONE); cancel.setVisibility(View.VISIBLE);
        } else if (wireless && status.equals("idle")) {
            lines("准备扫码","Ready to scan","请连接同一个 Wi-Fi。在电脑选择「局域网」和权限，再生成二维码。",
                "Use the same Wi-Fi. Choose LAN and permissions on the PC, then generate a QR code.");
        } else if (status.equals("camera_error")) {
            lines("无法打开相机","Camera unavailable","请允许相机权限并退出其他相机应用。","Allow camera access and close other camera apps.");
        } else if (status.equals("network_error")) {
            lines("网络不匹配","Network mismatch","请用同一局域网的 Wi-Fi，检查电脑所选网卡和二维码。","Use the same Wi-Fi subnet and check the selected PC address and QR code.");
        } else if (wireless && status.equals("pair")) {
            lines("正在连接电脑","Connecting to PC","正在通过局域网验证本次配对。","Verifying this LAN pairing.");
        } else if (wireless && (status.equals("pair_error") || status.equals("pending_error") || status.equals("active_error"))) {
            lines("局域网连接中断","LAN connection interrupted","请检查 Wi-Fi、电脑防火墙和配对时限。请重新生成二维码。",
                "Check Wi-Fi, firewall and expiry. Generate a new code on the PC.");
        }
        foot.setText((mode==2?lang("操作 + DeepSeek","Control + DeepSeek"):mode==1?lang("手动操作","Manual control"):lang("仅连接状态","Status only"))+
            (session!=null && session.minutes>0 ? "  ·  "+session.minutes+lang(" 分钟"," minutes"):lang("  ·  15 / 30 / 60 分钟","  ·  15 / 30 / 60 min")));
        limits.setText(mode==0 ? lang("不传输画面、声音或文件。离开此页会断开。","No screen, audio or files. Leaving this page disconnects.") :
            lang("仅限所选窗口。离开此页会断开。请勿输入敏感信息。","One window. Leaving disconnects. Avoid sensitive data."));
        if (verify && mode>0) {
            action.setText(mode==2?lang("代码一致，允许操作与 AI 协助","Match · Control + AI"):lang("代码一致，允许手动操作","Match · Manual control"));
            info.setText(mode==2?lang("确认后可查看、操作单个窗口。仅主动同意后才向 DeepSeek 发送单帧和任务。","One window. Sending a still and goal to DeepSeek requires separate approval."):
                lang("确认后可查看、点按、滚动和输入文字，不发给模型。","View, tap, scroll and type in one window. No model sharing."));
        }
        if (active && mode>0 && panel==null) {
            panel=new ControlPanel(this,session,ink,muted);
            controls.addView(panel, full());
            detail.setVisibility(View.GONE);
            info.setVisibility(View.GONE);
        } else info.setVisibility(View.VISIBLE);
        if (session!=null && (verify || "waiting".equals(status))) {
            info.append(lang("\n本次连接最长 ","\nSession limit: ")+session.minutes+lang(" 分钟。"," minutes."));
        } else if (session!=null && !active) foot.setText(lang("配对 5 分钟  ·  确认 3 分钟","Pairing 5 min  ·  Approval 3 min"));
        if (session != null) tick();
    }

    private void lines(String title, String titleEn, String desc, String descEn) {
        state.setText(lang(title, titleEn));
        info.setText(lang(desc, descEn));
    }

    int dp(int value) { return (int)(value * getResources().getDisplayMetrics().density + 0.5f); }
    private LinearLayout.LayoutParams full() { return new LinearLayout.LayoutParams(-1,-2); }
    private LinearLayout column(ViewGroup parent, int padding) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(padding),dp(padding),dp(padding),dp(padding));
        parent.addView(v, -1, -2);
        return v;
    }
    private TextView label(LinearLayout box, String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setText(value);
        t.setLineSpacing(dp(2), 1);
        box.addView(t, -2, -2);
        return t;
    }
    private Button button(LinearLayout box) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setMinHeight(dp(54));
        b.setFilterTouchesWhenObscured(true);
        b.setStateListAnimator(null);
        box.addView(b, full());
        return b;
    }
    private void gap(View v, int n) { ((LinearLayout.LayoutParams)v.getLayoutParams()).topMargin = dp(n); }
    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }
}
