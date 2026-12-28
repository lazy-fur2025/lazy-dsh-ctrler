using System.Diagnostics;
using System.IO;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Text;

namespace Dsh.Link;

// Never capture the desktop or submit global input. Only the chosen, visible, foreground
// client area can be printed. Mouse/character messages go to a child of that specific HWND.
internal sealed class SharedWindow(nint handle, uint pid, uint thread, string caption) : IWindow
{
    [StructLayout(LayoutKind.Sequential)] private struct Rect { public int left,top,right,bottom; }
    [StructLayout(LayoutKind.Sequential)] private struct FocusInfo {
        public int cbSize, flags;
        public nint active, focus, capture, menu, move, caret;
        public Rect rc;
    }
    private delegate bool Callback(nint w, nint arg);
    [DllImport("user32")] private static extern bool EnumWindows(Callback cb, nint arg);
    [DllImport("user32")] private static extern bool IsWindowVisible(nint w);
    [DllImport("user32")] private static extern bool IsWindowEnabled(nint w);
    [DllImport("user32")] private static extern bool IsChild(nint parent,nint child);
    [DllImport("user32")] private static extern bool IsIconic(nint w);
    [DllImport("user32")] private static extern nint GetForegroundWindow();
    [DllImport("user32")] private static extern uint GetWindowThreadProcessId(nint w,out uint process);
    [DllImport("user32")] private static extern bool GetClientRect(nint w,out Rect r);
    [DllImport("user32")] private static extern bool ClientToScreen(nint w,ref Point p);
    [DllImport("user32")] private static extern bool ScreenToClient(nint w,ref Point p);
    [DllImport("user32")] private static extern nint WindowFromPoint(Point p);
    [DllImport("user32")] private static extern nint GetAncestor(nint w,uint flags);
    [DllImport("user32")] private static extern bool GetGUIThreadInfo(uint id,ref FocusInfo f);
    [DllImport("user32")] private static extern bool PrintWindow(nint w,nint dc,uint flags);
    [DllImport("user32")] private static extern bool IsWindowUnicode(nint w);
    [DllImport("user32")] private static extern short GetAsyncKeyState(int vk);
    [DllImport("user32",CharSet=CharSet.Unicode)] private static extern int GetWindowTextW(nint w,StringBuilder title,int size);
    [DllImport("user32",CharSet=CharSet.Unicode)] private static extern nint SendMessageTimeoutW(nint hwnd,uint type,
        nint wp,nint lp,uint flags,uint timeout,out nint result);
    [DllImport("user32",CharSet=CharSet.Unicode)] private static extern int GetClassNameW(nint w,StringBuilder name,int size);
    private static readonly ImageCodecInfo Codec = ImageCodecInfo.GetImageEncoders().First(c=>c.FormatID==ImageFormat.Jpeg.Guid);
    private Size shown;
    private nint shownFocus;
    private readonly Dictionary<nint,(uint pid,uint thread)> renderers=new();
    private static bool BrowserClass(nint w)
    {
        var name=new StringBuilder(128);
        GetClassNameW(w,name,name.Capacity);
        return name.ToString() is "Chrome_RenderWidgetHostHWND" or "Chrome_WidgetWin_0" or "Chrome_WidgetWin_1"
            or "Chrome_WidgetWin_2" or "Intermediate D3D Window";
    }
    private static bool EdgeWebView(uint process)
    {
        try
        {
            using var app=Process.GetProcessById((int)process);
            string? path=app.MainModule?.FileName;
            if (string.IsNullOrEmpty(path) || !Path.GetFileName(path).Equals("msedgewebview2.exe", StringComparison.OrdinalIgnoreCase))
                return false;
            var parent=Path.GetDirectoryName(path);
            return parent!=null && Version.TryParse(Path.GetFileName(parent),out _) &&
                new[]{Environment.SpecialFolder.ProgramFiles,Environment.SpecialFolder.ProgramFilesX86}
                .Any(f=>Path.GetDirectoryName(parent)!.Equals(
                    Path.Combine(Environment.GetFolderPath(f),"Microsoft","EdgeWebView","Application"),
                    StringComparison.OrdinalIgnoreCase));
        }
        catch (Exception) { return false; }
    }
    private bool Descendant(nint w)
    {
        if (w==0 || !IsWindowVisible(w) || !IsWindowEnabled(w) || GetAncestor(w,2)!=handle) return false;
        if (w!=handle && !IsChild(handle,w)) return false;
        uint tid=GetWindowThreadProcessId(w,out uint process);
        if (tid==0 || process==0) return false;
        if (process==pid && tid==thread) return true;
        if (w==handle || !BrowserClass(w)) return false;
        if (renderers.TryGetValue(w,out var pinned)) return pinned==(process,tid);
        if (renderers.Count>=32 || (process!=pid && !EdgeWebView(process))) return false;
        renderers.Add(w,(process,tid));
        return true;
    }
    public override string ToString() => caption;
    private static bool Eligible(nint w)
    {
        if (!IsWindowVisible(w) || !IsWindowEnabled(w) || IsIconic(w)) return false;
        var b = new StringBuilder(256);
        GetClassNameW(w,b,b.Capacity);
        return b.ToString() is not ("Progman" or "WorkerW" or "Shell_TrayWnd" or "Shell_SecondaryTrayWnd"
            or "ConsoleWindowClass" or "CASCADIA_HOSTING_WINDOW_CLASS" or "#32770" or "Credential Dialog Xaml Host");
    }
    internal static SharedWindow[] Options()
    {
        List<SharedWindow> result=[];
        EnumWindows((w,_)=>{
            uint tid=GetWindowThreadProcessId(w,out uint process);
            if (process==Environment.ProcessId || process==0 || tid==0 || !Eligible(w)) return true;
            var text=new StringBuilder(160);
            if (GetWindowTextW(w,text,text.Capacity)>0)
                result.Add(new(w,process,tid,text.ToString().Replace('\n',' ').Replace('\r',' ')));
            return true;
        },0);
        return result.ToArray();
    }

    private bool Ready(out Size size)
    {
        size=Size.Empty;
        if (GetForegroundWindow()!=handle || !Eligible(handle) || GetWindowThreadProcessId(handle,out uint id)!=thread ||
            id!=pid || !GetClientRect(handle,out var r) || r.right is <40 or >5500 || r.bottom is <40 or >4200 ||
            (long)r.right*r.bottom>14000000) return false;
        var info=new FocusInfo{cbSize=Marshal.SizeOf<FocusInfo>()};
        if (!GetGUIThreadInfo(thread,ref info) || info.active!=handle || info.menu!=0 || info.move!=0) return false;
        size=new Size(r.right,r.bottom);
        return true;
    }
    public WindowFrame? Capture()
    {
        if (!Ready(out Size size)) return null;
        nint focused=Focus();
        using var src=new Bitmap(size.Width,size.Height,PixelFormat.Format24bppRgb);
        using (Graphics dc=Graphics.FromImage(src))
        {
            dc.Clear(Color.Black);
            var h=dc.GetHdc();
            try { if (!PrintWindow(handle,h,3)) return null; } // PW_CLIENTONLY | PW_RENDERFULLCONTENT
            finally { dc.ReleaseHdc(h); }
        }
        if (!Ready(out Size final) || size!=final) return null;
        double factor=Math.Min(1.0,1152.0/Math.Max(size.Width,size.Height));
        int width=Math.Max(1,(int)(size.Width*factor)),height=Math.Max(1,(int)(size.Height*factor));
        using var scaled=new Bitmap(width,height,PixelFormat.Format24bppRgb);
        using (var g=Graphics.FromImage(scaled))
        {
            g.InterpolationMode=InterpolationMode.HighQualityBilinear;
            g.DrawImage(src,0,0,width,height);
        }
        // Some accelerated windows return success with a blank bitmap. Do not deliver a blind click target.
        bool lit=false;
        for (int y=0;y<height && !lit;y+=Math.Max(1,height/42))
            for (int x=0;x<width;x+=Math.Max(1,width/64))
            {
                Color c=scaled.GetPixel(x,y);
                if (Math.Max(c.R,Math.Max(c.G,c.B))>12) { lit=true; break; }
            }
        if (!lit) return null;
        using var buf=new MemoryStream();
        using var parms=new EncoderParameters(1);
        parms.Param[0]=new EncoderParameter(System.Drawing.Imaging.Encoder.Quality,68L);
        scaled.Save(buf,Codec,parms);
        if (buf.Length>400000 || !Ready(out final) || final!=size) return null;
        var data=scaled.LockBits(new Rectangle(0,0,width,height),ImageLockMode.ReadOnly,PixelFormat.Format24bppRgb);
        byte[] pixels;
        try
        {
            if (data.Stride<=0) return null;
            pixels=new byte[data.Stride*height];
            Marshal.Copy(data.Scan0,pixels,0,pixels.Length);
        }
        finally { scaled.UnlockBits(data); }
        if (Focus()!=focused) return null;
        shown=size; shownFocus=focused;
        return new(buf.ToArray(),width,height,focused,size.Width,size.Height,pixels);
    }
    private bool Belongs(nint w) => Descendant(w) && GetForegroundWindow()==handle &&
        GetWindowThreadProcessId(handle,out uint owner)==thread && owner==pid;
    private nint Focus()
    {
        var info=new FocusInfo{cbSize=Marshal.SizeOf<FocusInfo>()};
        return GetGUIThreadInfo(thread,ref info) && info.active==handle && Belongs(info.focus) ? info.focus : 0;
    }
    private static bool Notify(nint target,uint type,nint wp,nint lp) =>
        SendMessageTimeoutW(target,type,wp,lp,0x23,75,out _)!=0; // bounded, stop on hang or exit
    private static nint Pack(Point p) => (p.X & 65535) | (p.Y << 16);
    public bool Apply(Gesture g)
    {
        if (!Ready(out var size) || size!=shown || Focus()!=shownFocus) return false;
        if (g.Kind=="backspace")
        {
            // Only the fixed Backspace action. No arbitrary keys, modifiers or desktop input.
            var target=Focus();
            if (g.Source!="manual" || target==0 || target!=shownFocus || !IsWindowUnicode(target)) return false;
            var name=new StringBuilder(128);
            GetClassNameW(target,name,name.Capacity);
            string cls=name.ToString();
            if (BrowserClass(target))
            {
                if (target==handle || !IsChild(handle,target) ||
                    GetAsyncKeyState(16)<0 || GetAsyncKeyState(17)<0 || GetAsyncKeyState(18)<0 ||
                    GetAsyncKeyState(91)<0 || GetAsyncKeyState(92)<0 ||
                    !Ready(out size) || size!=shown || Focus()!=target) return false;
                // Chromium handles Backspace as a key, not a printable WM_CHAR.
                bool downOk=Notify(target,0x0100,8,0x000e0001);
                return Belongs(target) && Focus()==target &&
                    Notify(target,0x0101,8,unchecked((int)0xc00e0001)) && downOk;
            }
            return (cls.Equals("Edit",StringComparison.OrdinalIgnoreCase) ||
                    cls.StartsWith("WindowsForms10.EDIT.",StringComparison.OrdinalIgnoreCase)) &&
                Ready(out size) && size==shown && Focus()==target && Notify(target,0x0102,8,1);
        }
        if (g.Kind=="text")
        {
            var focus=Focus();
            if (focus==0 || !IsWindowUnicode(focus)) return false;
            var budget=Stopwatch.StartNew();
            foreach (char c in g.Text)
                if (budget.ElapsedMilliseconds>240 || !Ready(out size) || size!=shown || Focus()!=focus ||
                    !Notify(focus,0x0102,c,1)) return false; // WM_CHAR, never keys/shortcuts/Enter
            return true;
        }
        Point screen=new((size.Width-1)*g.X/1000,(size.Height-1)*g.Y/1000);
        if (!ClientToScreen(handle,ref screen)) return false;
        nint child=WindowFromPoint(screen);
        if (!Belongs(child)) return false;
        var local=screen;
        if (!ScreenToClient(child,ref local) || !Ready(out size) || size!=shown || !Belongs(child)) return false;
        if (BrowserClass(child))
        {
            // Chromium dispatches based on the render widget under the pointer.
            if (!Notify(child,0x0200,0,Pack(local)) || !Ready(out size) || size!=shown ||
                WindowFromPoint(screen)!=child || !Belongs(child)) return false;
        }
        if (g.Kind is "up" or "down") return Notify(child,0x020a,(g.Kind=="up"?120:-120)<<16,Pack(screen));
        if (g.Kind!="click") return false;
        // Complete the same click on its original control, never another foreground window.
        bool down=Notify(child,0x0201,1,Pack(local));
        return Descendant(child) && Notify(child,0x0202,0,Pack(local)) && down;
    }
}
