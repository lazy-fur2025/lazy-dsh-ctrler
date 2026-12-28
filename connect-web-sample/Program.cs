using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Web.WebView2.Core;
namespace Dsh.Link.WebSample;
internal static class Program
{
    [DllImport("user32")] private static extern bool SetForegroundWindow(IntPtr h);
    [STAThread]
    private static void Main()
    {
        ApplicationConfiguration.Initialize();
        using var form=new Form {Text="DSH Web Test",ClientSize=new Size(700,420),StartPosition=FormStartPosition.CenterScreen,
            FormBorderStyle=FormBorderStyle.FixedSingle,MaximizeBox=false,AutoScaleMode=AutoScaleMode.None};
        using var view=new WebView2 {Dock=DockStyle.Fill};
        form.Controls.Add(view);
        form.Shown+=async (_,_)=>{
            try
            {
                var testData=Path.Combine(AppContext.BaseDirectory,"web-test-profile");
                var env=await CoreWebView2Environment.CreateAsync(null,testData);
                await view.EnsureCoreWebView2Async(env);
                view.CoreWebView2.Settings.AreDefaultContextMenusEnabled=false;
                view.CoreWebView2.Settings.AreDevToolsEnabled=false;
                view.CoreWebView2.Settings.AreBrowserAcceleratorKeysEnabled=false;
                view.CoreWebView2.NewWindowRequested+=(_,e)=>e.Handled=true;
                view.CoreWebView2.NavigationStarting+=(_,e)=>{if(!e.Uri.StartsWith("about:blank") && !e.Uri.StartsWith("data:text/html")) e.Cancel=true;};
                view.CoreWebView2.WebMessageReceived+=(_,e)=>{
                    string count=e.TryGetWebMessageAsString();
                    if (System.Text.RegularExpressions.Regex.IsMatch(count,@"^\d{1,5} \d{1,5} \d{1,5}$"))
                        {
                            form.Text="DSH Web Test | "+count;
                            if(count=="0 0 0") {
                                form.Activate(); view.Focus();
                                // Only request activation of this new test form, once. Windows may refuse.
                                SetForegroundWindow(form.Handle);
                            }
                        }
                };
                view.NavigateToString("""
                    <!doctype html><meta charset=utf-8>
                    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'none'; base-uri 'none'; form-action 'none'">
                    <style>
                    *{box-sizing:border-box}body{margin:0;background:#edf2fc;color:#1d2750;font:4vmin system-ui;text-align:center;}
                    button,input{position:absolute;left:10vw;width:80vw;border-radius:2vmin;border:0;text-align:center;font:600 5vmin system-ui}
                    button{top:25vh;height:30vh;color:white;background:#2556cf}button:hover{background:#1e45ad}
                    input{top:65vh;height:15vh;color:#213041}div{margin-top:6vh;font-weight:700}p{position:absolute;bottom:0;width:100%}
                    </style>
                    <div>测试中 · 仅点击窗口标题栏</div>
                    <button id=b>程序测试，请勿手动点击</button><input id=e placeholder="点这里输入测试文字" maxlength=80 autocomplete=off>
                    <p id=r></p>
                    <script>
                    let a=0,w=0;function update(){
                        b.textContent=a>0?'已点击 '+a+' 次':'程序测试，请勿手动点击';r.textContent='滚动 '+w+'　字数 '+e.value.length;
                        window.chrome.webview.postMessage([a,w,e.value.length].join(' '));
                    }
                    b.onclick=()=>{a++;update()};
                    document.addEventListener('wheel',()=>{w++;update()});
                    e.oninput=update;update();
                    </script>
                    """);
                view.Focus(); form.Activate();
                view.CoreWebView2.NavigationCompleted+=(_,e)=>{if(e.IsSuccess) form.Activate();};
            }
            catch (Exception e) {form.Text="DSH Web Test | failed "+e.GetType().Name;}
        };
        Application.Run(form);
    }
}
