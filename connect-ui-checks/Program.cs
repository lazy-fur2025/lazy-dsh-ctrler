using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json;
using Dsh.Link;

internal static class WindowTest
{
    [DllImport("user32")] private static extern uint GetWindowThreadProcessId(nint w,out uint pid);
    [DllImport("user32")] private static extern nint GetForegroundWindow();
    [DllImport("user32")] private static extern nint WindowFromPoint(Point p);
    [DllImport("user32")] private static extern bool ClientToScreen(nint w,ref Point p);
    [DllImport("user32")] private static extern nint GetAncestor(nint w,uint flags);
    [DllImport("user32",CharSet=CharSet.Unicode)] private static extern int GetClassNameW(nint w,System.Text.StringBuilder name,int size);
    [STAThread] private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        bool editing=args.SequenceEqual(new[]{"web-edit"});
        bool web=editing || args.SequenceEqual(new[]{"web"});
        string sample=Path.GetFullPath(Path.Combine(AppContext.BaseDirectory,web ?
            "../../../../connect-web-sample/bin/Release/net10.0-windows/LinkWebSample.exe" :
            "../../../../connect-sample/bin/Release/net10.0-windows/LinkSample.exe"));
        string prefix=web?"DSH Web Test | 0 0 0":"DSH Link · 练习板";
        using var child=Process.Start(new ProcessStartInfo(sample){UseShellExecute=false,Arguments="--local-test"})!;
        try
        {
            child.WaitForInputIdle(4000);
            var until=Environment.TickCount64+90_000;
            nint h;
            do {
                Thread.Sleep(150);
                child.Refresh();
                h=child.MainWindowHandle;
            } while ((h==0 || GetForegroundWindow()!=h || !child.MainWindowTitle.StartsWith(prefix)) &&
                Environment.TickCount64<until && !child.HasExited);
            Console.WriteLine($"Practice ready={child.MainWindowTitle.StartsWith(prefix)}, foreground={h!=0 && GetForegroundWindow()==h}, visible={h!=0}");
            uint thread=GetWindowThreadProcessId(h,out uint pid);
            if (pid!=child.Id || h==0 || GetForegroundWindow()!=h || !child.MainWindowTitle.StartsWith(prefix))
                throw new Exception("Practice window is not in front.");
            var practice=new SharedWindow(h,pid,thread,"blank practice");
            var desk=new Desk(1,practice);
            long seq=0;
            WindowReply Request(string frame="",string kind="refresh",int x=0,int y=0,string text="") {
                Thread.Sleep(130);
                if (GetForegroundWindow()!=h || GetWindowThreadProcessId(h,out var owner)!=thread || owner!=pid)
                    throw new Exception("Practice window lost focus.");
                var packet=JsonSerializer.SerializeToElement(new{version=1,type="WINDOW_REQUEST",connection_id="",authorization_id="",
                    host_session_id="",op_seq=++seq,frame_id=frame,source="manual",kind,x,y,text});
                return desk.Poll(packet,fn=>fn(),CancellationToken.None);
            }
            void Confirm(string role,string expected, WindowReply reply) {
                long end=Environment.TickCount64+1500;
                do { Thread.Sleep(50); child.Refresh(); }
                while (!child.MainWindowTitle.Contains(expected) && Environment.TickCount64<end);
                if (!child.MainWindowTitle.Contains(expected) || reply.Result!="submitted")
                    throw new Exception(role+" "+reply.Result+" / practice counters "+child.MainWindowTitle);
                Console.WriteLine("PASS "+role);
            }
            Thread.Sleep(500);
            var first=Request();
            for(int i=0; i<5 && first.Frame==null; i++) first=Request();
            if(first.Frame==null) throw new Exception("practice preview missing");
            using var bitmap=new Bitmap(new MemoryStream(first.Frame.Jpeg));
            if (web)
            {
                var blue=bitmap.GetPixel(bitmap.Width/2-120,(int)(bitmap.Height*.4));
                if (blue.B<145 || blue.R>110) throw new Exception("WebView preview missing");
                Console.WriteLine("PASS web-capture");
                var where=new Point(335,167);
                if(!ClientToScreen(h,ref where)) throw new Exception("screen");
                nint hit=WindowFromPoint(where);
                if(GetAncestor(hit,2)!=h) throw new Exception("Practice control covered");
                uint tid=GetWindowThreadProcessId(hit,out uint process);
                var name=new System.Text.StringBuilder(150);
                GetClassNameW(hit,name,name.Capacity);
                Console.WriteLine($"Window probe: {name} same_thread={tid==thread} same_process={pid==process}");
                if(child.MainWindowTitle!=prefix) throw new Exception("unexpected counter change");
                var clicked=Request(first.Id,"click",480,400);
                Thread.Sleep(600); child.Refresh();
                Console.WriteLine("WebView click status "+clicked.Result+" / changed="+child.MainWindowTitle.StartsWith("DSH Web Test | 1 "));
                Confirm("web-button","DSH Web Test | 1 ",clicked);
                if (editing) {
                    if(Request(Request().Id,"click",470,720).Result!="submitted") throw new Exception("web-focus");
                    Thread.Sleep(300);
                    Confirm("web-type","DSH Web Test | 1 0 2",Request(Request().Id,"text",0,0,"你好"));
                    Confirm("web-emoji","DSH Web Test | 1 0 4",Request(Request().Id,"text",0,0,"😸"));
                    Confirm("web-emoji-erase","DSH Web Test | 1 0 2",Request(Request().Id,"backspace"));
                    Confirm("web-backspace","DSH Web Test | 1 0 1",Request(Request().Id,"backspace"));
                    return;
                }
                var wheel=Request(Request().Id,"down",500,500);
                Thread.Sleep(500); child.Refresh();
                Console.WriteLine($"WebView wheel: {wheel.Result} / {child.MainWindowTitle}");
                bool wheelSuccess=wheel.Result=="submitted" && child.MainWindowTitle=="DSH Web Test | 1 1 0";
                if(wheelSuccess) Console.WriteLine("PASS web-scroll");
                if (Request(Request().Id,"click",470,720).Result!="submitted") throw new Exception("web-focus");
                Thread.Sleep(200);
                var typingFrame=Request();
                Console.WriteLine($"WebView focus available: {typingFrame.Frame?.Focus!=0}");
                var typed=Request(typingFrame.Id,"text",0,0,"你好");
                Thread.Sleep(400); Confirm("web-type",wheelSuccess?"DSH Web Test | 1 1 2":"DSH Web Test | 1 0 2",typed);
                if(!wheelSuccess) throw new Exception("WebView wheel counter mismatch");
                Confirm("web-emoji","DSH Web Test | 1 1 4", Request(Request().Id,"text",0,0,"😸"));
                Confirm("web-emoji-erase","DSH Web Test | 1 1 2",Request(Request().Id,"backspace"));
                Confirm("web-backspace","DSH Web Test | 1 1 1",Request(Request().Id,"backspace"));
                return;
            }
            if (bitmap.Width!=570 || bitmap.Height!=365 || bitmap.GetPixel(110,130).B<150
                || bitmap.GetPixel(110,130).R>100) throw new Exception("practice pixels");
            Console.WriteLine("PASS single-window-capture");
            Confirm("single-window-click","点击 1",Request(first.Id,"click",500,400));
            if (Request(first.Id,"click",500,400).Result!="stale") throw new Exception("reused frame");
            Console.WriteLine("PASS single-window-stale");
            Confirm("single-window-scroll","滚动 1",Request(Request().Id,"up",500,500));
            if (Request(Request().Id,"click",300,739).Result!="submitted") throw new Exception("focus");
            Confirm("single-window-type","字数 2",Request(Request().Id,"text",0,0,"你好"));
            Confirm("single-window-backspace","字数 1",Request(Request().Id,"backspace"));
            Confirm("single-window-emoji","字数 3",Request(Request().Id,"text",0,0,"😸"));
            Confirm("single-window-emoji-erase","字数 1",Request(Request().Id,"backspace"));
        }
        finally { if (!child.HasExited) child.CloseMainWindow(); }
    }
}
