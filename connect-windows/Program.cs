using Microsoft.Win32;

namespace Dsh.Link;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        ApplicationConfiguration.Initialize();
        using var single = new Mutex(true, @"Local\DSH.Link.USB.Preview", out bool first);
        if (!first) { MessageBox.Show("请使用已经打开的 DSH Link 窗口。", "DSH Link"); return; }
        Application.Run(new LinkForm());
    }
}

internal sealed class LinkForm : Form
{
    private static readonly Color Ink = Color.FromArgb(23,35,61);
    private static readonly Color Blue = Color.FromArgb(47,87,216);
    private static readonly Color Muted = Color.FromArgb(78,97,127);
    private static readonly Color Green = Color.FromArgb(0,117,86);
    private static readonly Color Red = Color.FromArgb(179,48,52);
    private static Label Line(string text, int size, Color color, bool bold = false) => new() {
        Text = text, Dock=DockStyle.Fill, TextAlign=ContentAlignment.MiddleLeft,
        Font=new Font("Microsoft YaHei UI",size,bold ? FontStyle.Bold : FontStyle.Regular, GraphicsUnit.Point),
        ForeColor=color, Margin = new Padding(0)
    };
    private static Button ButtonOf(string title) => new() {
        Text=title, FlatStyle=FlatStyle.Flat, Dock=DockStyle.Fill, Cursor=Cursors.Hand,
        Font=new Font("Microsoft YaHei UI",11,FontStyle.Bold), ForeColor=Color.White,
        BackColor=Blue, FlatAppearance={BorderSize=0}, Margin = new Padding(0,4,0,4)
    };
    private readonly Label footer=Line("",10,Muted);
    private static ComboBox Choice() => new() {Dock=DockStyle.Fill,DropDownStyle=ComboBoxStyle.DropDownList,
        Font=new Font("Microsoft YaHei UI",11),Margin=new Padding(0,5,0,3)};
    private readonly ComboBox route=Choice(),adapter=Choice(),access=Choice(),window=Choice(),duration=Choice();
    private int Minutes => duration.SelectedIndex switch {0=>15,1=>30,2=>60,_=>throw new InvalidDataException()};
    private readonly LinkLabel reload=new(){Text="刷新列表",AutoSize=true,LinkColor=Blue,Anchor=AnchorStyles.Right};
    private readonly PictureBox qr=new(){Dock=DockStyle.Fill,BackColor=Color.White,SizeMode=PictureBoxSizeMode.Zoom,Visible=false};
    private readonly Panel display=new(){Dock=DockStyle.Fill,Margin=Padding.Empty};
    private readonly TableLayoutPanel grid=new(){Dock=DockStyle.Fill,ColumnCount=1,Padding=new Padding(26,16,26,20),RowCount=15};
    private bool Lan => route.SelectedIndex==1;
    private int Mode => Lan?access.SelectedIndex:0;
    private readonly Label badge = Line("USB   /   未连接",10,Blue,true);
    private readonly Label title = Line("连接手机",23,Ink,true);
    private readonly Label body = Line("用数据线连接手机，允许 USB 调试。在 DSH Link 体验版里打开「连接电脑」，再在两端点击「开始配对」。",11,Muted);
    private readonly Label code = Line("手机   ──────   Windows",15,Blue,true);
    private readonly Label meta = Line("会话时长可选，两端都能断开。",10,Muted);
    private readonly Label time = Line("",10,Muted,true);
    private readonly Button primary = ButtonOf("开始配对"), secondary = ButtonOf("取消");
    private readonly System.Windows.Forms.Timer timer = new() { Interval=250 };
    private readonly LinkLabel choose = new() { Text="选择 adb.exe", AutoSize=true, LinkColor=Blue, Anchor=AnchorStyles.Right };
    private ProgressInfo view = new("idle");
    private LinkRun? running;
    private string? adb = Usb.FindAdb();
    private bool quit;
    private long lastTick = Environment.TickCount64;

    internal LinkForm()
    {
        Text = "DSH Link   ·   USB 连接";
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(528, 677);
        MinimumSize = Size;
        MaximizeBox = false;
        BackColor = Color.FromArgb(243,246,252);
        StartPosition = FormStartPosition.CenterScreen;

        grid.AutoScroll=true;
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
        foreach (int size in new[]{34,53,68,42,42,42,42,42,72,43,32,56,50,52,0})
            grid.RowStyles.Add(new RowStyle(size==0?SizeType.Percent:SizeType.Absolute, size==0?100:size));
        Controls.Add(grid);
        var top = new TableLayoutPanel {Dock=DockStyle.Fill,ColumnCount=2,RowCount=1,Margin=Padding.Empty};
        top.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
        top.ColumnCount=3;
        top.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        top.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        top.Controls.Add(badge,0,0);
        top.Controls.Add(choose,1,0);
        top.Controls.Add(reload,2,0);
        code.TextAlign=ContentAlignment.MiddleCenter;
        code.BackColor=Color.White;
        code.Font=new Font("Microsoft YaHei UI",18,FontStyle.Bold);
        secondary.ForeColor=Ink;
        secondary.BackColor=Color.White;
        secondary.Visible=false;
        display.Controls.Add(code);
        display.Controls.Add(qr);
        Control[] rows = [top,title,body,route,adapter,access,window,duration,display,meta,time,primary,secondary,footer];
        for (int i=0;i<rows.Length;i++) grid.Controls.Add(rows[i],0,i);
        duration.Items.AddRange(["连接后使用 15 分钟","连接后使用 30 分钟（默认）","连接后使用 60 分钟"]);
        duration.SelectedIndex=1;
        duration.SelectedIndexChanged+=(_,_)=>{if (running==null) LayoutStage("idle");};
        route.Items.AddRange(["USB   ·   数据线","局域网   ·   手机扫码"]);
        access.Items.AddRange(["仅连接状态","手动操作   ·   单个窗口","手动 + DeepSeek   ·   允许单帧云端分析"]);
        access.SelectedIndex=0;
        route.SelectedIndex=1;
        route.SelectedIndexChanged+=(_,_)=>{access.SelectedIndex=0; Options();};
        access.SelectedIndexChanged+=(_,_)=>Options();
        reload.LinkClicked+=(_,_)=>Options();
        Options();
        choose.LinkClicked += (_,_) => PickAdb();
        primary.Click += (_,_) => ClickMain();
        secondary.Click += (_,_) => {
            if (running == null) return;
            if (view.Step=="verify") { running.Decide(false); WaitForEnd("正在拒绝"); }
            else CancelSession();
        };
        timer.Tick += (_,_) => Tick();
        timer.Start();
        SystemEvents.SessionSwitch += SessionSwitch;
        SystemEvents.PowerModeChanged += PowerSwitch;
        FormClosing += (_,e) => {
            if (running != null) { e.Cancel=true; quit=true; CancelSession(); }
        };
        FormClosed += (_,_) => {
            SystemEvents.SessionSwitch -= SessionSwitch;
            SystemEvents.PowerModeChanged -= PowerSwitch;
            timer.Dispose();
        };
    }

    private void SessionSwitch(object sender, SessionSwitchEventArgs args) => Interrupt();
    private void PowerSwitch(object sender, PowerModeChangedEventArgs args)
    {
        if (args.Mode is PowerModes.Suspend or PowerModes.Resume) Interrupt();
    }
    private void Interrupt()
    {
        running?.Stop();
        if (IsHandleCreated && !IsDisposed) BeginInvoke(CancelSession);
    }

    private void Options()
    {
        if (running!=null) return;
        try
        {
            var saved=adapter.SelectedItem;
            adapter.Items.Clear(); window.Items.Clear();
            if (Lan)
            {
                adapter.Items.AddRange(LanAddress.Options());
                if (adapter.Items.Count>0) adapter.SelectedIndex=Math.Max(0,saved==null?0:adapter.Items.IndexOf(saved));
                if (Mode>0)
                {
                    window.Items.Add("请选择要分享的窗口");
                    window.Items.AddRange(SharedWindow.Options());
                    window.SelectedIndex=0;
                }
            }
            ShowStep(new("idle"));
            title.Text="连接手机";
            body.Text=Lan ? (adapter.Items.Count==0 ? "没有可用的局域网地址，请连接可信网络，再刷新列表。" :
                "选择手机所在网络的电脑地址和本次权限。手机连同一 Wi-Fi 后，打开「连接电脑 → 局域网」扫码。") :
                "用数据线连接手机并允许 USB 调试。打开 DSH Link 体验版的「连接电脑」，在两端点击「开始配对」。";
            Text="DSH Link   ·   "+(Lan?"局域网":"USB")+" 连接";
        }
        catch { primary.Enabled=false; body.Text="无法枚举网络或窗口，请刷新列表。"; }
    }

    private void LayoutStage(string step)
    {
        float scale=DeviceDpi/96f;
        bool idle=step=="idle", scan=step=="scan";
        route.Visible=idle; adapter.Visible=access.Visible=idle && Lan; window.Visible=idle && Mode>0;
        reload.Visible=idle && Lan; choose.Visible=idle && !Lan;
        qr.Visible=scan; code.Visible=!scan;
        if (!scan && qr.Image!=null) {qr.Image.Dispose(); qr.Image=null;}
        foreach(int n in new[]{3,4,5,6}) grid.RowStyles[n].Height=idle && (n==3 || Lan && (n!=6 || Mode>0))?42*scale:0;
        duration.Visible=idle;
        grid.RowStyles[7].Height=idle?42*scale:0;
        grid.RowStyles[8].Height=(scan?235:idle?66:108)*scale;
        grid.RowStyles[9].Height=scan ? 0 : 43*scale;
        grid.RowStyles[11].Height=primary.Visible || idle || step=="verify" || step=="active"?56*scale:0;
        grid.RowStyles[12].Height=idle || step=="active" ? 0 : 50*scale;
        footer.Text=Mode switch { 1=>$"仅所选窗口  ·  点击、滚动和文字输入  ·  {Minutes} 分钟",
            2=>$"单帧和任务可发给 DeepSeek  ·  逐次确认  ·  {Minutes} 分钟",
            _=>$"仅显示连接状态  ·  不分享画面  ·  {Minutes} 分钟" };
    }

    private void PickAdb()
    {
        using var file = new OpenFileDialog { Title="选择 Android Platform-Tools 里的 adb.exe",
            Filter="Android Debug Bridge|adb.exe",FileName="adb.exe",CheckFileExists=true };
        if (file.ShowDialog(this)==DialogResult.OK && Path.GetFileName(file.FileName).Equals("adb.exe", StringComparison.OrdinalIgnoreCase))
            adb = file.FileName;
    }

    private async void ClickMain()
    {
        if (running != null)
        {
            if (view.Step=="verify" && Environment.TickCount64<view.End) {
                primary.Enabled=false;
                running.Decide(true);
            } else if (view.Step=="active") CancelSession();
            return;
        }
        if (!Lan && adb==null) PickAdb();
        if (!Lan && adb==null) return;
        var local=Lan ? adapter.SelectedItem as LanAddress : null;
        var target=Mode==0?null:window.SelectedItem as SharedWindow;
        if (Lan && local==null) { body.Text="请连接局域网并刷新地址。"; return; }
        if (Mode!=0 && target==null) { body.Text="请先选择要分享的普通应用窗口。"; return; }
        LinkRun? current = null;
        IProgress<ProgressInfo> progress = new Progress<ProgressInfo>(next => {
            if (current != null && ReferenceEquals(current, running) && !current.Closing && view.Step!="ending")
                ShowStep(next);
        });
        current = new LinkRun(adb??"",progress.Report,local,Mode,target,Minutes);
        running = current;
        ShowStep(new("pair", "", Environment.TickCount64+Protocol.PairMs));
        string result = await Task.Run(current.Run);
        running=null;
        if (quit) { Close(); return; }
        access.SelectedIndex=0;
        ShowStep(new("idle"));
        body.Text=result;
        Text="DSH Link   ·   "+result + (Lan?" / LAN":" / USB");
    }

    private void ShowStep(ProgressInfo next)
    {
        view=next;
        string s=next.Step;
        bool done=s=="idle", active=s=="active";
        badge.ForeColor=active?Green:Blue;
        badge.Text="DSH LINK   /   "+(Lan?"LAN":"USB")+"     ·     " + (done?"未连接":active?"已连接":"配对中");
        if (s=="scan")
        {
            using var data=QRCoder.QRCodeGenerator.GenerateQrCode(next.Code,QRCoder.QRCodeGenerator.ECCLevel.M);
            using var png=new QRCoder.PngByteQRCode(data);
            using var stream=new MemoryStream(png.GetGraphic(6));
            using var src=Image.FromStream(stream);
            qr.Image=new Bitmap(src);
            qr.BringToFront();
            view=next with {Code=""};
        }
        code.Text=s=="scan"?"":next.Code.Length>0?next.Code:active?"已通过双端确认":Lan?"Wi-Fi   ──────   Windows":"USB   ──────   Windows";
        code.ForeColor=badge.ForeColor;
        meta.AutoEllipsis=true;
        meta.Text=Mode>0 ? "窗口   ·   " + window.SelectedItem : next.Host!=""?"电脑 ID   "+next.Host:
            Lan?"仅在可信网络配对。请勿分享二维码。":"只连接一部已授权的 USB 手机。";
        primary.Visible=done || s=="verify" || active;
        primary.Enabled=true;
        primary.BackColor=active?Red:Blue;
        primary.Text=done?(Lan?"生成配对二维码":"开始配对"):active?"断开连接":Mode switch {
            1=>"代码一致，允许手动操作", 2=>"代码一致，允许操作与 DeepSeek 协助", _=>"代码一致，允许连接" };
        secondary.Visible=!done && !active;
        secondary.Enabled=true;
        secondary.Text=s=="verify"?"拒绝":"取消";
        LayoutStage(s);
        (title.Text, body.Text)=s switch {
            "scan"=>("用手机扫描二维码","仅供本次配对。5 分钟内扫码。请勿分享二维码，扫码后有 3 分钟核对代码。"),
            "pair"=>("正在等待手机","请在手机的「连接电脑」页面点击「开始配对」。保持手机解锁，并让该页面停在前台。"),
            "tls"=>("正在核验身份","正在验证手机与电脑的本次连接证书。"),
            "verify"=>("核对两端的代码","确认手机和本窗口显示相同的代码后，再分别允许连接。"),
            "waiting"=>("等待手机确认","电脑已经同意，请在手机上核对代码并确认。"),
            "active"=>("手机已连接",Mode==0?"当前只显示连接状态。任一端都能断开。":"请把所选窗口切到前台。切换应用暂停共享，返回此处可以断开连接。"),
            _=>("连接已结束","本次连接已关闭。")
        };
        Text="DSH Link   ·   "+title.Text+"   /   "+(Lan?"LAN":"USB") + (Mode==0?" · 仅连接":Mode==1?" · 手动":" · 手动 + AI");
        Tick();
    }

    private void WaitForEnd(string text)
    {
        view=new("ending");
        title.Text=text;
        LayoutStage("ending");
        body.Text=Lan?"正在关闭本次连接。":"正在关闭本次连接并清理 USB 转发。";
        badge.Text="DSH LINK   /   "+(Lan?"LAN":"USB");
        code.Text="—";
        meta.Text=time.Text="";
        primary.Visible=secondary.Visible=false;
    }
    private void CancelSession()
    {
        if (running==null) return;
        running.Stop(view.Step=="active");
        WaitForEnd("正在断开");
    }
    private void Tick()
    {
        long now=Environment.TickCount64;
        bool gap = now-lastTick>6000;
        lastTick=now;
        if (view.End==0) { time.Text=""; return; }
        if (gap || now>=view.End) { CancelSession(); return; }
        long seconds=(view.End-now+999)/1000;
        string step=view.Step switch { "scan" or "pair"=>"配对剩余", "verify" or "waiting"=>"确认剩余", "active"=>"会话剩余",_=>"剩余" };
        time.Text=$"{step}   {seconds/60:00}:{seconds%60:00}";
    }
}
