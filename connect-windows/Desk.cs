using System.Security.Cryptography;
using System.Text.Json;
using static Dsh.Link.Protocol;

namespace Dsh.Link;

internal sealed record WindowFrame(byte[] Jpeg, int Width, int Height, nint Focus=0, int SourceWidth=0, int SourceHeight=0, byte[]? Bgr=null);
internal sealed record Gesture(string Source, string Kind, int X, int Y, string Text);
internal interface IWindow
{
    WindowFrame? Capture();
    bool Apply(Gesture gesture);
}
internal sealed record WindowReply(string Id, string Result, WindowFrame? Frame);

internal sealed class Desk(int mode, IWindow target)
{
    private long seq, next;
    private string picture = "";
    private byte[]? previous;
    private long born;
    private WindowFrame? reference;
    private nint editFocus;
    private long editUntil;
    private int editBudget;
    private void ForgetEdit() { editFocus=0; editUntil=0; editBudget=0; }

    // Only a narrow, isolated caret-shaped delta in raw pixels can be ignored for a manual
    // interaction. JPEG compression can change a whole block. Never relax the AI check.
    internal static bool CaretOnly(WindowFrame before,WindowFrame after,Gesture g)
    {
        if (g.Source!="manual" || before.Focus==0 || before.Focus!=after.Focus ||
            before.SourceWidth!=after.SourceWidth || before.SourceHeight!=after.SourceHeight ||
            before.Width!=after.Width || before.Height!=after.Height ||
            before.Bgr is not byte[] a || after.Bgr is not byte[] b || a.Length!=b.Length ||
            a.Length!=(before.Width*3+3)/4*4*before.Height) return false;
        int minX=before.Width,minY=before.Height,maxX=-1,maxY=-1,count=0;
        int stride=(before.Width*3+3)/4*4;
        for(int y=0;y<before.Height;y++)
        {
            int start=y*stride;
            if(a.AsSpan(start,before.Width*3).SequenceEqual(b.AsSpan(start,before.Width*3))) continue;
            for(int x=0;x<before.Width;x++)
            {
                int i=start+x*3;
                if(a[i]==b[i] && a[i+1]==b[i+1] && a[i+2]==b[i+2]) continue;
                minX=Math.Min(minX,x); minY=Math.Min(minY,y);
                maxX=Math.Max(maxX,x); maxY=Math.Max(maxY,y);
                if(maxX-minX>=5 || maxY-minY>=52) return false;
                count++;
            }
        }
        if(maxY-minY<5 || count<(maxY-minY+1)) return false;
        if(g.Kind=="click")
        {
            int x=g.X*before.Width/1000,y=g.Y*before.Height/1000;
            if(x>=minX-12 && x<=maxX+12 && y>=minY-12 && y<=maxY+12) return false;
        }
        return true;
    }

    internal static string[] Rights(int mode) => mode switch {
        0 => ["REMOTE_CONNECT"],
        1 => ["REMOTE_CONNECT", "REMOTE_VIEW", "REMOTE_MOUSE", "REMOTE_KEYBOARD"],
        2 => ["REMOTE_CONNECT", "REMOTE_VIEW", "REMOTE_MOUSE", "REMOTE_KEYBOARD", "REMOTE_AGENT_VISION"],
        _ => throw new InvalidDataException()
    };
    internal static Gesture Parse(JsonElement msg, int mode)
    {
        var g = new Gesture(msg.GetProperty("source").GetString()!,msg.GetProperty("kind").GetString()!,
            msg.GetProperty("x").GetInt32(),msg.GetProperty("y").GetInt32(),msg.GetProperty("text").GetString()!);
        Require(mode is 1 or 2 && (g.Source=="manual" || mode==2 && g.Source=="assistant"));
        Require(g.X is >=0 and <= 1000 && g.Y is >=0 and <=1000 && g.Text!=null);
        if (g.Kind=="text")
        {
            Require(g.X==0 && g.Y==0 && g.Text is {Length:>0 and <=100});
            for (int i=0; i<g.Text!.Length; i++)
            {
                char c=g.Text[i];
                if (char.IsSurrogate(c)) {
                    Require(g.Source=="manual" && char.IsSurrogatePair(g.Text,i));
                    i++;
                }
                else Require(!char.IsControl(c) &&
                    c is not ('\u2028' or '\u2029' or >= '\u202a' and <= '\u202e' or >= '\u2066' and <= '\u2069'));
            }
        }
        else if (g.Kind=="backspace")
            Require(g.Source=="manual" && g.Text=="" && g.X==0 && g.Y==0);
        else Require((g.Kind is "click" or "up" or "down") && g.Text=="");
        return g;
    }

    // Only the socket reader calls this. It cannot queue a second action behind the first.
    internal WindowReply Poll(JsonElement msg, Func<Func<bool>,bool> commit, CancellationToken ct)
    {
        Shape(msg,"version","type","authorization_id","connection_id","host_session_id","op_seq",
            "frame_id","source","kind","x","y","text");
        long now=Environment.TickCount64;
        Require(msg.GetProperty("op_seq").GetInt64()==++seq);
        bool rateLimited=now<next;
        next=now+35;
        bool pull=msg.GetProperty("kind").GetString()=="refresh";
        string frame=msg.GetProperty("frame_id").GetString()!;
        Gesture? gesture=null;
        if (pull)
            Require(frame=="" && msg.GetProperty("source").GetString()=="manual" &&
                msg.GetProperty("x").GetInt32()==0 && msg.GetProperty("y").GetInt32()==0 && msg.GetProperty("text").GetString()=="");
        else { Require(Id(frame)); gesture=Parse(msg,mode); }
        ct.ThrowIfCancellationRequested();
        WindowFrame? Capture()
        {
            ct.ThrowIfCancellationRequested();
            var f=target.Capture();
            if (f!=null) Require(f.Jpeg.Length is >0 and <= 524288 && f.Width is >0 and <=1280 && f.Height is >0 and <=1280);
            return f;
        }
        if (rateLimited)
        {
            // Discard rapid taps rather than queuing them for later or killing the session.
            previous=null; reference=null; picture=""; ForgetEdit();
            return new("","blocked",null);
        }
        WindowFrame? current=Capture();
        string result="live";
        if (current==null || current.Focus!=editFocus || now>=editUntil) ForgetEdit();
        if (gesture!=null)
        {
            bool fresh=current!=null && previous!=null && picture==frame && reference!=null &&
                Environment.TickCount64-born<60000 && current.Focus==reference.Focus &&
                current.SourceWidth==reference.SourceWidth && current.SourceHeight==reference.SourceHeight &&
                (CryptographicOperations.FixedTimeEquals(previous,SHA256.HashData(current.Jpeg)) || CaretOnly(reference,current,gesture));
            if (!fresh) { result="stale"; ForgetEdit(); }
            else if (gesture.Kind=="backspace" && (editFocus==0 || editBudget<=0))
                result="blocked";
            else
            {
                ct.ThrowIfCancellationRequested();
                nint focus=current!.Focus;
                result=commit(()=>target.Apply(gesture)) ? "submitted" : "blocked";
                current=Capture();
                if (result!="submitted" || current==null || current.Focus!=focus || focus==0 || gesture.Source!="manual")
                    ForgetEdit();
                else if (gesture.Kind=="text") {
                    editFocus=focus;
                    editBudget=Math.Min(100,editBudget+System.Globalization.StringInfo.ParseCombiningCharacters(gesture.Text).Length);
                    editUntil=Environment.TickCount64+60000;
                }
                else if (gesture.Kind=="backspace") { if (--editBudget==0) ForgetEdit(); }
                else ForgetEdit();
            }
            previous=null; reference=null; // an accepted or refused intent consumes this interaction
        }
        if (current==null)
        {
            previous=null; reference=null; picture="";
            return new("",gesture==null?"paused":result,null);
        }
        byte[] hash=SHA256.HashData(current.Jpeg);
        if (previous==null || reference==null || current.Focus!=reference.Focus || current.SourceWidth!=reference.SourceWidth ||
            current.SourceHeight!=reference.SourceHeight || !CryptographicOperations.FixedTimeEquals(previous,hash) || now-born>=60000)
        {
            previous=hash; picture=RandomId(); born=now;
        }
        reference=current;
        return new(picture,result,current);
    }
}
