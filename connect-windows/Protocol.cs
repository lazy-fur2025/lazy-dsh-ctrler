using System.Net.Security;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Dsh.Link;

internal sealed record ProgressInfo(string Step, string Code = "", long End = 0, string Host = "");

internal sealed class Protocol(WebSocket ws, string host, string epoch, string pairing, Action<ProgressInfo> report, int mode = 0, IWindow? target = null, int minutes = 30)
{
    internal const int PairMs=300_000, ApproveMs=180_000;
    internal static int Lifetime(int minutes) => minutes switch {
        15 or 30 or 60 => minutes*60_000, _ => throw new InvalidDataException("Unsupported duration")
    };
    private readonly int activeMs=Lifetime(minutes);
    private readonly Desk? desk = mode==0 ? null : new Desk(mode, target ?? throw new InvalidDataException());
    private readonly string connection = RandomId();
    private readonly string grant = RandomId();
    private readonly string hostSession = RandomId();
    private readonly TaskCompletionSource<bool> decision = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly TaskCompletionSource stop = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly object gate = new();
    private enum Phase { Initial, Pending, Issued, Active, Closed }
    private Phase phase;
    private long hardEnd, approvalEnd, activateEnd;
    private static long Now => Environment.TickCount64;
    private static long Utc => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    internal static string RandomId() => Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(16));
    internal static bool Id(string? value) => value is { Length: 32 } && value.All(char.IsAsciiHexDigitLower);

    public void Decide(bool allow)
    {
        lock (gate)
        {
            if (phase == Phase.Pending && Now < approvalEnd) decision.TrySetResult(allow);
        }
    }

    internal void Stop()
    {
        lock (gate) { phase = Phase.Closed; stop.TrySetResult(); }
    }

    internal static void Require(bool condition)
    {
        if (!condition) throw new InvalidDataException("连接请求无效或已经失效。");
    }

    internal static async Task<WebSocket> Upgrade(SslStream ssl, int port, CancellationToken ct, string? lanAddress=null)
    {
        string profile=lanAddress==null ? "dsh-remote-v1" : "dsh-window-v2";
        string address=lanAddress ?? "127.0.0.1";
        // Strictly the companion's version-13 client, no cookies, extensions, forwarded headers or proxy.
        var header = new byte[2048];
        int count = 0;
        do {
            Require(count < header.Length);
            await ssl.ReadExactlyAsync(header.AsMemory(count++, 1), ct);
        } while (count < 4 || !header.AsSpan(count - 4, 4).SequenceEqual("\r\n\r\n"u8));
        string[] h = Encoding.ASCII.GetString(header, 0, count).Split("\r\n");
        const string prefix = "Sec-WebSocket-Key: ";
        Require(h.Length == 9 && h[0] == "GET /connect HTTP/1.1" && h[1] == $"Host: {address}:{port}"
            && h[2] == "Upgrade: websocket" && h[3] == "Connection: Upgrade"
            && h[4] == "Sec-WebSocket-Version: 13" && h[5] == "Sec-WebSocket-Protocol: " + profile
            && h[6].StartsWith(prefix, StringComparison.Ordinal));
        string key = h[6][prefix.Length..];
        Require(key.Length == 24 && Convert.FromBase64String(key).Length == 16);
        string proof = Convert.ToBase64String(SHA1.HashData(Encoding.ASCII.GetBytes(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
        string answer = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            $"Sec-WebSocket-Protocol: {profile}\r\nSec-WebSocket-Accept: " + proof + "\r\n\r\n";
        await ssl.WriteAsync(Encoding.ASCII.GetBytes(answer), ct);
        return WebSocket.CreateFromStream(ssl, true, profile, Timeout.InfiniteTimeSpan);
    }

    internal static void Shape(JsonElement obj, params string[] keys)
    {
        Require(obj.ValueKind == JsonValueKind.Object);
        var expected = new HashSet<string>(keys, StringComparer.Ordinal);
        foreach (var f in obj.EnumerateObject()) Require(expected.Remove(f.Name));
        Require(expected.Count == 0);
    }

    internal static string Token(JsonElement obj, string key)
    {
        string? id = obj.GetProperty(key).GetString();
        Require(Id(id));
        return id!;
    }

    internal static void Request(JsonElement msg, string link, int mode = 0)
    {
        Shape(msg, "version","type","connection_id","request_id","session_id","origin","permissions","scope");
        Require(msg.GetProperty("type").GetString() == "AUTH_REQUEST" && msg.GetProperty("version").GetInt32() == 1
            && Token(msg, "connection_id") == link && Token(msg, "session_id") != Token(msg,"request_id")
            && msg.GetProperty("origin").GetString() == "NATIVE_UI_USER");
        JsonElement roles = msg.GetProperty("permissions");
        Require(roles.ValueKind == JsonValueKind.Array && roles.EnumerateArray().Select(p=>p.GetString()).SequenceEqual(Desk.Rights(mode)));
        Shape(msg.GetProperty("scope"));
    }

    private async Task<JsonElement> Read(CancellationToken ct)
    {
        byte[] buf = new byte[4096];
        int count=0;
        while (true)
        {
            var r=await ws.ReceiveAsync(buf.AsMemory(count),ct);
            Require(r.MessageType==WebSocketMessageType.Text && r.Count>0);
            count+=r.Count;
            if (r.EndOfMessage) break;
            Require(count<buf.Length);
        }
        using var doc = JsonDocument.Parse(buf.AsMemory(0, count), new JsonDocumentOptions { MaxDepth = 5 });
        JsonElement m = doc.RootElement;
        Require(m.GetProperty("version").GetInt32() == 1);
        return m.Clone();
    }

    private async Task Send(object obj, CancellationToken ct)
    {
        using var write = CancellationTokenSource.CreateLinkedTokenSource(ct);
        write.CancelAfter(2000);
        await ws.SendAsync(JsonSerializer.SerializeToUtf8Bytes(obj).AsMemory(), WebSocketMessageType.Text, true, write.Token);
    }

    internal async Task<string> Run(CancellationToken ct)
    {
        try
        {
            using var start = CancellationTokenSource.CreateLinkedTokenSource(ct);
            start.CancelAfter(9000);
            var hello = await Read(start.Token);
            Shape(hello, "version", "type", "host_id");
            Require(hello.GetProperty("type").GetString() == "HELLO" && Token(hello, "host_id") == host);
            await Send(new { version=1, type="HELLO_OK", host_id=host, host_epoch=epoch, pairing_id=pairing, connection_id=connection }, start.Token);
            var intent = await Read(start.Token);
            Request(intent, connection, mode);
            string session = Token(intent, "session_id"), request = Token(intent, "request_id"), nonce = RandomId();
            var snapshot = new { session_id=session, origin="NATIVE_UI_USER", permissions=Desk.Rights(mode), scope=new {} };
            lock (gate)
            {
                Require(phase == Phase.Initial);
                phase = Phase.Pending;
                approvalEnd = Now + ApproveMs;
            }
            using var pending = CancellationTokenSource.CreateLinkedTokenSource(ct);
            pending.CancelAfter(ApproveMs);
            await Send(new { version=1, type="AUTH_CHALLENGE", connection_id=connection, request_id=request, nonce,
                approval_expires_at=Utc+ApproveMs, session_minutes=minutes, request_snapshot=snapshot }, pending.Token);
            string code = (nonce[..4] + "  " + nonce[4..8]).ToUpperInvariant();
            report(new("verify", code, approvalEnd, host));

            var phone = Read(pending.Token);
            var local = decision.Task.WaitAsync(pending.Token);
            var first = await Task.WhenAny(phone, local);
            Task<JsonElement>? incoming = null;
            if (first == phone)
            {
                // A phone can leave immediately after confirming. Keep one read outstanding
                // while the PC user is deciding. A close or a premature message ends the request.
                await phone;
                incoming = Read(ct);
                await Task.WhenAny(incoming, local);
                if (incoming.IsCompleted)
                {
                    await incoming;
                    throw new InvalidDataException("手机已结束本次申请。");
                }
            }
            if (!await local)
            {
                await Send(new {version=1,type="AUTH_DENIED",connection_id=connection,request_id=request,reason="REVOKED"}, ct);
                return "已拒绝这次请求";
            }
            report(new("waiting", code, approvalEnd, host));
            var confirm = await phone;
            Shape(confirm, "version","type","connection_id","request_id","nonce");
            Require(confirm.GetProperty("type").GetString()=="AUTH_CONFIRM" && Token(confirm,"connection_id")==connection
                && Token(confirm,"request_id")==request && Token(confirm,"nonce")==nonce);
            long issued = Utc;
            lock (gate)
            {
                Require(phase == Phase.Pending && Now < approvalEnd && !ct.IsCancellationRequested);
                phase = Phase.Issued;
                hardEnd = Now + activeMs;
                activateEnd = Now + 15_000;
            }
            using var activate = CancellationTokenSource.CreateLinkedTokenSource(ct);
            activate.CancelAfter(15_000);
            var authorization = new {
                authorization_id=grant, host_id=host, host_epoch=epoch, pairing_id=pairing, connection_id=connection,
                session_id=session, origin="NATIVE_UI_USER", permissions=Desk.Rights(mode), scope=new {},
                issued_at=issued, expires_at=issued+activeMs, revocation_status="ISSUED", state_revision=1
            };
            await Send(new {version=1,type="AUTH_GRANTED",connection_id=connection,authorization}, activate.Token);
            var ack = incoming == null ? await Read(activate.Token) : await incoming.WaitAsync(activate.Token);
            Shape(ack,"version","type","connection_id","authorization_id","state_revision","session_id");
            Require(ack.GetProperty("type").GetString()=="AUTH_ACTIVATE" && Token(ack,"connection_id")==connection
                && Token(ack,"authorization_id")==grant && ack.GetProperty("state_revision").GetInt32()==1
                && Token(ack,"session_id")==session);
            lock (gate)
            {
                Require(phase == Phase.Issued && Now < activateEnd && !ct.IsCancellationRequested);
                phase = Phase.Active;
            }
            await Send(new {version=1,type="AUTH_ACTIVE",connection_id=connection,authorization_id=grant,
                host_session_id=hostSession,state_revision=2}, activate.Token);
            report(new("active", "", hardEnd, host));
            return await Heartbeats(ct);
        }
        finally { Stop(); }
    }


    private async Task<string> Heartbeats(CancellationToken ct)
    {
        long next=Now, last=next;
        string? token=null;
        Task<JsonElement> input=Read(ct);
        bool StillActive() => phase==Phase.Active && !ct.IsCancellationRequested && Now<hardEnd && Now-last<6000;
        bool Commit(Func<bool> action)
        {
            lock (gate) return StillActive() && action();
        }
        while (true)
        {
            if (stop.Task.IsCompleted)
            {
                await Send(new {version=1,type="AUTH_STATE",connection_id=connection,authorization_id=grant,
                    host_session_id=hostSession,revocation_status="REVOKED",state_revision=3,reason="REVOKED",
                    fenced=true,cleanup_status="COMPLETE"},ct);
                return "电脑已断开";
            }
            if (Now >= hardEnd || Now-last>=6000) { Stop(); return "连接已到期"; }
            if (token==null && Now>=next)
            {
                token=RandomId();
                await Send(new {version=1,type="LIVENESS_CHALLENGE",connection_id=connection,authorization_id=grant,
                    host_session_id=hostSession,challenge_id=token},ct);
            }
            long limit=Math.Min(hardEnd, token==null ? next : last+6000);
            var winner=await Task.WhenAny(stop.Task,input,Task.Delay((int)Math.Max(0,limit-Now),ct));
            ct.ThrowIfCancellationRequested();
            if (winner!=input) continue;
            JsonElement msg=await input;
            Require(Token(msg,"connection_id")==connection && Token(msg,"authorization_id")==grant);
            string? type=msg.GetProperty("type").GetString();
            if (type=="REVOKE")
            {
                Shape(msg, "type","version","connection_id","authorization_id");
                Stop();
                try { await Send(new {version=1,type="REVOKE_ACK",connection_id=connection,
                    authorization_id=grant,state_revision=3,fenced=true,cleanup_status="COMPLETE"},ct); }
                catch (Exception e) when (e is IOException or WebSocketException) { }
                return "手机已断开";
            }
            Require(Token(msg,"host_session_id")==hostSession);
            if (type=="WINDOW_REQUEST" && desk!=null)
            {
                using var wait=CancellationTokenSource.CreateLinkedTokenSource(ct);
                wait.CancelAfter((int)Math.Max(1,Math.Min(2400,limit+4000-Now)));
                // If PrintWindow stalls, the timed-out worker cannot submit a later gesture.
                WindowReply reply;
                try
                {
                    reply=await Task.Run(()=>desk.Poll(msg,fn=>Commit(()=>!wait.IsCancellationRequested && fn()),wait.Token),wait.Token)
                        .WaitAsync(wait.Token);
                }
                finally { wait.Cancel(); }
                var image=reply.Frame;
                byte[] metadata=JsonSerializer.SerializeToUtf8Bytes(new {version=1,type="WINDOW_RESULT",connection_id=connection,
                    authorization_id=grant,host_session_id=hostSession,op_seq=msg.GetProperty("op_seq").GetInt64(),
                    frame_id=reply.Id,result=reply.Result,width=image?.Width??0,height=image?.Height??0,bytes=image?.Jpeg.Length??0});
                using var write=CancellationTokenSource.CreateLinkedTokenSource(ct);
                write.CancelAfter(1800);
                async Task Emit(byte[] data,WebSocketMessageType kind)
                {
                    ValueTask submission;
                    lock (gate)
                    {
                        if (!StillActive()) return;
                        submission=ws.SendAsync(data.AsMemory(),kind,true,write.Token);
                    }
                    await submission;
                }
                await Emit(metadata,WebSocketMessageType.Text);
                if (image!=null) await Emit(image.Jpeg,WebSocketMessageType.Binary);
            }
            else
            {
                Shape(msg,"version","type","connection_id","authorization_id","host_session_id","challenge_id");
                Require(token!=null && Now<last+6000 && Now<hardEnd && type=="LIVENESS_RESPONSE" && Token(msg,"challenge_id")==token);
                last=Now;
                next=last+2000;
                token=null;
            }
            input=Read(ct);
        }
    }
}
