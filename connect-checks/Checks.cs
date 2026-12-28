using System.Text;
using System.Security.Cryptography;
using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Text.Json;
using Dsh.Link;

static void Assert(bool condition, string message)
{
    if (!condition) throw new Exception(message);
}

// The real Windows state machine, one isolated loopback peer per case. No ADB or phone is used.
static async Task Exercise(string scenario)
{
    using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(13));
    CancellationToken ct = timeout.Token;
    using var listener = new TcpListener(IPAddress.Loopback, 0);
    listener.Start(1);
    using var device = new TcpClient();
    await device.ConnectAsync(IPAddress.Loopback, ((IPEndPoint)listener.LocalEndpoint).Port, ct);
    using var desktop = await listener.AcceptTcpClientAsync(ct);
    listener.Stop();
    using var server = WebSocket.CreateFromStream(desktop.GetStream(), true, "dsh-remote-v1", Timeout.InfiniteTimeSpan);
    using var client = WebSocket.CreateFromStream(device.GetStream(), false, "dsh-remote-v1", Timeout.InfiniteTimeSpan);
    string host = Protocol.RandomId(), session = Protocol.RandomId(), request = Protocol.RandomId();
    var ready = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    int activations = 0;
    int minutes=scenario switch { "short"=>15,"long"=>60,_=>30 };
    int mode=scenario switch { "manual" or "invalid-assist" or "cancel-capture" or "bad-refresh" => 1, "assist" => 2, _=>0 };
    var target=new FakeWindow();
    var serverProtocol = new Protocol(server, host, Protocol.RandomId(), Protocol.RandomId(), info => {
        if (info.Step=="verify") ready.TrySetResult(true);
        if (info.Step=="active") Interlocked.Increment(ref activations);
    },mode,mode==0?null:target,minutes);
    async Task Send(object o) => await client.SendAsync(JsonSerializer.SerializeToUtf8Bytes(o).AsMemory(), WebSocketMessageType.Text, true, ct);
    async Task<JsonElement> Read(string type)
    {
        byte[] buffer = new byte[4096];
        var block = await client.ReceiveAsync(buffer.AsMemory(), ct);
        Assert(block.EndOfMessage && block.MessageType == WebSocketMessageType.Text, type);
        var msg = JsonSerializer.Deserialize<JsonElement>(buffer.AsSpan(0, block.Count));
        Assert(msg.GetProperty("type").GetString() == type, type);
        return msg;
    }
    Task<string> run = serverProtocol.Run(ct);
    await Send(new {version=1,type="HELLO",host_id=host});
    string connection = Protocol.Token(await Read("HELLO_OK"),"connection_id");
    string[] rights = scenario == "scope" ? ["REMOTE_CONNECT","REMOTE_VIEW"] : Desk.Rights(mode);
    await Send(new {version=1,type="AUTH_REQUEST",connection_id=connection,request_id=request,session_id=session,
        origin="NATIVE_UI_USER",permissions=rights,scope=new {}});
    if (scenario == "scope")
    {
        try { await run; throw new Exception("Accepted disabled scope"); } catch (InvalidDataException) { }
        Assert(activations==0,"scope");
        return;
    }
    var challenge=await Read("AUTH_CHALLENGE");
    await ready.Task.WaitAsync(ct);
    long left=challenge.GetProperty("approval_expires_at").GetInt64()-DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    Assert(challenge.GetProperty("session_minutes").GetInt32()==minutes,"duration prompt");
    Assert(left>175_000 && left<=180_000 && Protocol.PairMs==300_000,"pairing deadline");
    if (scenario=="deny")
    {
        serverProtocol.Decide(false);
        await Read("AUTH_DENIED");
        await run.WaitAsync(ct);
        Assert(activations==0,"denied request activated");
        return;
    }
    if (scenario=="phone-first" || scenario=="phone-cancel") {
        await Send(new {version=1,type="AUTH_CONFIRM",connection_id=connection,request_id=request,nonce=Protocol.Token(challenge,"nonce")});
        await Task.Delay(120,ct);
        Assert(activations==0 && !run.IsCompleted,"phone alone");
        if (scenario=="phone-cancel") {
            client.Abort();
            device.Close();
            try { await run.WaitAsync(TimeSpan.FromSeconds(2)); } catch (WebSocketException) { }
            catch (IOException) { }
            Assert(activations==0,"cancelled approval");
            return;
        }
        serverProtocol.Decide(true);
    } else {
        serverProtocol.Decide(true);
        await Task.Delay(80,ct);
        Assert(activations==0 && !run.IsCompleted,"PC alone");
        await Send(new {version=1,type="AUTH_CONFIRM",connection_id=connection,request_id=request,nonce=Protocol.Token(challenge,"nonce")});
    }
    var grant=(await Read("AUTH_GRANTED")).GetProperty("authorization");
    Assert(grant.GetProperty("expires_at").GetInt64()-grant.GetProperty("issued_at").GetInt64()==minutes*60_000L,"active deadline");
    string auth = Protocol.Token(grant, "authorization_id");
    Assert(activations==0 && grant.GetProperty("permissions").GetArrayLength()==rights.Length,"grant is not activation");
    await Send(new {version=1,type="AUTH_ACTIVATE",connection_id=connection,authorization_id=auth,state_revision=1,session_id=session});
    var ack=await Read("AUTH_ACTIVE");
    string remote = Protocol.Token(ack,"host_session_id");
    var ping=await Read("LIVENESS_CHALLENGE");
    Assert(activations==1,"one active");
    if (scenario=="timeout")
    {
        string result = await run.WaitAsync(ct);
        Assert(result.Contains("超时") || result.Contains("到期"),"missed heartbeat");
        return;
    }
    await Send(new {version=1,type="LIVENESS_RESPONSE",connection_id=connection,authorization_id=auth,host_session_id=remote,challenge_id=Protocol.Token(ping,"challenge_id")});
    if (mode!=0)
    {
        long seq=0;
        async Task Ask(string kind,string frame,string source="manual") {
            await Send(new {version=1,type="WINDOW_REQUEST",connection_id=connection,authorization_id=auth,host_session_id=remote,
                op_seq=++seq,frame_id=frame,source,kind,x=kind=="refresh" && scenario!="bad-refresh"?0:500,y=kind=="refresh"?0:500,text=""});
        }
        async Task<string> Result(string expected) {
            var pending=Read("WINDOW_RESULT");
            if (await Task.WhenAny(pending,run)==run) throw new Exception("window task ended: "+await run);
            var msg=await pending;
            Assert(msg.GetProperty("result").GetString()==expected && msg.GetProperty("op_seq").GetInt64()==seq,"wrong outcome");
            if (expected=="paused") return "";
            byte[] bytes=new byte[4096];
            var r=await client.ReceiveAsync(bytes.AsMemory(),ct);
            Assert(r.MessageType==WebSocketMessageType.Binary && r.Count==msg.GetProperty("bytes").GetInt32()
                && r.Count==target.Bytes.Length && bytes.AsSpan(0,r.Count).SequenceEqual(target.Bytes),"binary");
            return Protocol.Token(msg,"frame_id");
        }
        await Ask("refresh","");
        if (scenario=="bad-refresh") {
            try { await run; throw new Exception("invalid refresh coordinates accepted"); } catch(InvalidDataException) {}
            Assert(target.N==0,"refresh action"); return;
        }
        string image=await Result("live");
        await Task.Delay(175,ct);
        if (scenario=="invalid-assist") {
            await Ask("click",image,"assistant");
            try { await run; throw new Exception("assistant accepted on manual grant"); } catch(InvalidDataException) {}
            Assert(target.N==0,"unauthorized action");
            return;
        }
        if (scenario=="cancel-capture") {
            target.Pause=true;
            await Ask("click",image);
            await target.Capturing.Task.WaitAsync(ct);
            serverProtocol.Stop();
            target.Release.Set();
            await Read("AUTH_STATE"); await run;
            Assert(target.N==0,"commit after cancel");
            return;
        }
        await Ask("click",image,mode==2?"assistant":"manual");
        string second=await Result("submitted");
        Assert(second!=image && target.N==1,"action");
        await Task.Delay(180,ct); await Ask("click",image); await Result("stale");
        Assert(target.N==1,"old image reused");
        await Task.Delay(170,ct); target.Front=false; await Ask("refresh",""); await Result("paused");
        Assert(target.N==1,"out of focus");
        serverProtocol.Stop(); await Read("AUTH_STATE"); await run;
        return;
    }
    if (scenario=="cable-loss") {
        client.Abort();
        device.Close();
        try { await run.WaitAsync(TimeSpan.FromSeconds(2)); throw new Exception("unexpected result"); }
        catch (WebSocketException) { } catch (IOException) { }
        return;
    }
    if (scenario=="phone-first")
    {
        await Send(new{version=1,type="REVOKE",connection_id=connection,authorization_id=auth});
        var msg=await Read("REVOKE_ACK");
        Assert(msg.GetProperty("fenced").GetBoolean() && (await run).Contains("手机已断开"),"phone stop");
    }
    else
    {
        var next=await Read("LIVENESS_CHALLENGE");
        Assert(Protocol.Token(next,"challenge_id")!=Protocol.Token(ping,"challenge_id"),"challenge reused");
        serverProtocol.Stop();
        var state=await Read("AUTH_STATE");
        Assert(state.GetProperty("revocation_status").GetString()=="REVOKED" && (await run).Contains("电脑已断开"),"Windows stop");
    }
}
foreach (string test in new[] {"deny","scope","phone-first","pc-first","cable-loss","timeout","phone-cancel","manual","assist","invalid-assist","cancel-capture","bad-refresh","short","long"})
{
    await Exercise(test);
    Console.WriteLine("PASS " + test);
}

foreach (int invalid in new[]{-1,0,5,45,90,600,Int32.MaxValue})
{
    try { Protocol.Lifetime(invalid); throw new Exception("bad duration"); } catch(InvalidDataException) {}
}
Console.WriteLine("PASS invalid-duration");
var a=new LanAddress("test",IPAddress.Parse("192.168.2.10"),24);
Assert(a.SameLan(IPAddress.Parse("192.168.2.15")) && !a.SameLan(IPAddress.Parse("192.168.2.0"))
    && !a.SameLan(IPAddress.Parse("192.168.3.11")) && !a.SameLan(IPAddress.Parse("192.168.2.255"))
    && !a.SameLan(IPAddress.Loopback) && !LanAddress.Private(IPAddress.Parse("203.0.113.8")),"network");
Console.WriteLine("PASS lan-prefix");
using (var cts=new CancellationTokenSource(TimeSpan.FromSeconds(10)))
{
    using var key=ECDsa.Create(ECCurve.NamedCurves.nistP256);
    using var invitation=new Invitation(a.Ip,54001,1);
    string[] qr=invitation.Qr.Split('|');
    Assert(qr.Length==6 && qr[3]=="1" && qr[4]=="30","QR");
    var pub=key.ExportSubjectPublicKeyInfo();
    string prefix=string.Join('|',qr[..5])+"|"+Convert.ToBase64String(pub);
    byte[] secret=Convert.FromHexString(qr[5]);
    byte[] Mac(string s)=>HMACSHA256.HashData(secret,Encoding.ASCII.GetBytes(s));
    byte[] request=[..pub,..Mac("phone|"+prefix)];
    using var stream=new MemoryStream();
    await stream.WriteAsync(request); stream.Position=0;
    string host=Protocol.RandomId(), pairing=Protocol.RandomId();
    using var cert=await invitation.Exchange(stream,host,pairing,cts.Token);
    var all=stream.ToArray();
    int size=System.Buffers.Binary.BinaryPrimitives.ReadUInt16BigEndian(all.AsSpan(123));
    var body=Encoding.ASCII.GetString(all,125,size);
    Assert(body.StartsWith(host+"|"+pairing+"|") && body.Split('|').Length==5 &&
        all.AsSpan(125+size).SequenceEqual(Mac("pc|"+prefix+"|"+body)), "invite");
    Console.WriteLine("PASS lan-invitation");
    stream.Position=0;
    try { using var replay=await invitation.Exchange(stream,host,pairing,cts.Token);throw new Exception("reused"); }
    catch (InvalidDataException) {}
    Console.WriteLine("PASS one-shot");
    using var other=new Invitation(a.Ip,54001,2);
    stream.Position=0;
    try { using var wrong=await other.Exchange(stream,host,pairing,cts.Token);throw new Exception("wrong code"); }
    catch (InvalidDataException) {}
    Console.WriteLine("PASS wrong-qr");
}
foreach (string invalid in new[]{"key","enter","cmd","upload","drag","paste","clipboard","none"})
{
    try { Desk.Parse(JsonSerializer.SerializeToElement(new{kind=invalid,x=0,y=0,text="",source="manual"}),1);
        throw new Exception("unknown"); } catch (InvalidDataException) {}
}
Console.WriteLine("PASS action-allowlist");
foreach (string text in new[]{"","\t","\n","x\r","x\u202e",new string('x',101)})
{
    try { Desk.Parse(JsonSerializer.SerializeToElement(new{kind="text",x=0,y=0,text,source="manual"}),1);
        throw new Exception("invalid text"); } catch (InvalidDataException) {}
}
Assert(Desk.Parse(JsonSerializer.SerializeToElement(new{kind="text",x=0,y=0,text="你好",source="manual"}),1).Text=="你好","unicode");
Console.WriteLine("PASS text-policy");
{
    JsonElement Action(string kind,string source,string text="",int x=0) =>
        JsonSerializer.SerializeToElement(new{kind,source,text,x,y=0});
    Assert(Desk.Parse(Action("text","manual","😸👩‍💻"),1).Text=="😸👩‍💻","manual emoji");
    Console.WriteLine("PASS manual-emoji");
    foreach (var invalid in new[]{ Action("text","assistant","😸"),Action("backspace","assistant"),
            Action("backspace","manual","x"),Action("backspace","manual","",1) }) {
        try {Desk.Parse(invalid,2);throw new Exception("unexpected input permission");}
        catch(InvalidDataException){}
    }
    Console.WriteLine("PASS no-assistant-extension");
    var win=new FakeWindow{Focus=5};
    var editDesk=new Desk(1,win);
    long serial=0;
    WindowReply SendInputTest(string kind,string frame="",string text="") {
        Thread.Sleep(55);
        var data=JsonSerializer.SerializeToElement(new {version=1,type="WINDOW_REQUEST",connection_id="",authorization_id="",
            host_session_id="",op_seq=++serial,frame_id=frame,source="manual",kind,x=0,y=0,text});
        return editDesk.Poll(data,fn=>fn(),CancellationToken.None);
    }
    string Fresh()=>SendInputTest("refresh").Id;
    Assert(SendInputTest("backspace",Fresh()).Result=="blocked" && win.N==0,"no prior typing");
    var first=SendInputTest("text",Fresh(),"👩‍💻");
    Assert(SendInputTest("backspace",first.Id).Result=="submitted","emoji erase");
    Assert(SendInputTest("backspace",Fresh()).Result=="blocked" && win.N==2,"too many deletions");
    Console.WriteLine("PASS manual-edit-grapheme-budget");
    SendInputTest("text",Fresh(),"测试");
    win.Focus=9;
    Assert(SendInputTest("backspace",Fresh()).Result=="blocked" && win.N==3,"changed focus");
    SendInputTest("text",Fresh(),"测试");
    SendInputTest("click",Fresh());
    Assert(SendInputTest("backspace",Fresh()).Result=="blocked" && win.N==5,"new click");
    Console.WriteLine("PASS forget-edit-on-focus-click");
}

static void CheckFrameMatching()
{
    byte[] orig=new byte[80*3*80];
    byte[] cursor=(byte[])orig.Clone();
    for (int y=36;y<54;y++) cursor[y*240+120]=255;
    var first=new WindowFrame([1],80,80,7,80,80,orig);
    var now=first with { Bgr=cursor };
    var tap=new Gesture("manual","click",140,140,"");
    Assert(Desk.CaretOnly(first,now,tap),"isolated caret");
    Assert(!Desk.CaretOnly(first,now,tap with { Source="assistant" }),"assistant must match exact image");
    Assert(!Desk.CaretOnly(first,now,tap with { X=500,Y=500 }),"tap on change");
    Assert(!Desk.CaretOnly(first,now with { Focus=8 },tap),"focus change");
    Assert(!Desk.CaretOnly(first,now with { SourceWidth=340 },tap),"resize");
    cursor[10]=10;
    Assert(!Desk.CaretOnly(first,now,tap),"other UI changed");
    Console.WriteLine("PASS caret-only-manual");
    Console.WriteLine("PASS changed-target-rejected");
    Console.WriteLine("PASS focus-and-size-rejected");
    Console.WriteLine("PASS assistant-exact-match");
}
CheckFrameMatching();

internal sealed class FakeWindow : IWindow
{
    public nint Focus;
    public bool Front=true, Pause;
    public int N;
    public TaskCompletionSource Capturing=new(TaskCreationOptions.RunContinuationsAsynchronously);
    public ManualResetEventSlim Release=new();
    public readonly byte[] Bytes=Enumerable.Repeat((byte)3,1000).ToArray();
    public WindowFrame? Capture()
    {
        if (Pause) { Capturing.TrySetResult(); Release.Wait(2000); }
        return Front ? new WindowFrame(Bytes,80,60,Focus):null;
    }
    public bool Apply(Gesture gesture) { N++; return true; }
}
