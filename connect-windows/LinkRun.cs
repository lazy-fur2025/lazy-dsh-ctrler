using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Security.Authentication;

namespace Dsh.Link;

internal sealed class LinkRun(string adb, Action<ProgressInfo> report, LanAddress? lan=null, int mode=0, IWindow? target=null, int minutes=30)
{
    private readonly CancellationTokenSource end = new();
    private volatile Protocol? protocol;
    private volatile bool closing;
    private static readonly string Epoch = Protocol.RandomId();

    internal void Decide(bool allow) => protocol?.Decide(allow);
    internal void Stop(bool graceful = false)
    {
        closing = true;
        protocol?.Stop();
        if (graceful) end.CancelAfter(1200);
        else end.Cancel();
    }
    internal bool Closing => closing;

    internal async Task<string> Run()
    {
        string stage = "USB";
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(end.Token);
            timeout.CancelAfter(Protocol.PairMs);
            if (lan!=null)
            {
                stage="局域网配对";
                return await PairLocal(lan,timeout);
            }
            Protocol.Require(mode==0 && target==null);
            await using var usb = new Usb(adb);
            var (ticket, pub) = await usb.WaitForPhone(timeout.Token);
            stage = "创建临时身份";
            using var identity = new Identity(pub);
            string host = GetHost(), pairing = Protocol.RandomId();
            using var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.ExclusiveAddressUse = true;
            listener.Start(1);
            int port = ((IPEndPoint)listener.LocalEndpoint).Port;
            if (port < 49152 || port > 65535) throw new InvalidDataException("请重试以选择新的临时端口。");
            report(new("tls", "", Environment.TickCount64 + 15_000, host));
            timeout.CancelAfter(15_000);
            stage = "建立临时 USB 通道";
            await usb.Pair(ticket, port, host, pairing, identity, timeout.Token);
            using TcpClient peer = await listener.AcceptTcpClientAsync(timeout.Token);
            listener.Stop();
            peer.NoDelay = true;
            stage = "验证双向证书";
            using var tls = await identity.Authenticate(peer.GetStream(), timeout.Token);
            stage = "协商连接";
            using var ws = await Protocol.Upgrade(tls, port, timeout.Token);
            end.Token.ThrowIfCancellationRequested();
            var p = new Protocol(ws, host, Epoch, pairing, report, minutes:minutes);
            protocol = p;
            stage = "确认或维持会话";
            return await p.Run(end.Token);
        }
        catch (OperationCanceledException) { return closing ? "已断开" : stage + "超时，请重新配对"; }
        catch (Exception ex) when (closing && ex is not IOException) { return "已断开"; }
        catch (Exception ex)
        {
            // Don't show ADB output, device identifiers, SPKIs or raw protocol messages.
            string detail = ex switch {
                InvalidDataException => "请求无效或已过期",
                AuthenticationException => "请检查两台设备的时间",
                WebSocketException => "手机已离开或连接已断开",
                System.Security.Cryptography.CryptographicException => "系统无法创建或核验密钥",
                IOException io when stage=="USB" || stage=="建立临时 USB 通道" => io.Message,
                _ => "请检查手机连接后重新配对"
            };
            return $"{stage}中断 · {detail}";
        }
        finally { protocol?.Stop(); closing = true; }
    }

    private async Task<string> PairLocal(LanAddress local, CancellationTokenSource timeout)
    {
        Protocol.Require(mode is >=0 and <=2 && (mode==0)==(target==null) && LanAddress.Options().Contains(local));
        using var listener=new TcpListener(local.Ip,0);
        listener.ExclusiveAddressUse=true;
        listener.Start(1);
        var port=((IPEndPoint)listener.LocalEndpoint).Port;
        Protocol.Require(port is >=49152 and <=65535);
        timeout.CancelAfter(Protocol.PairMs);
        using var invite=new Invitation(local.Ip,port,mode,minutes);
        report(new("scan", invite.Qr, Environment.TickCount64+Protocol.PairMs));
        using var peer=await listener.AcceptTcpClientAsync(timeout.Token);
        listener.Stop();
        Protocol.Require(peer.Client.RemoteEndPoint is IPEndPoint remote && local.SameLan(remote.Address));
        peer.NoDelay=true;
        string host=GetHost(), pairing=Protocol.RandomId();
        report(new("tls","",Environment.TickCount64+15_000,host));
        timeout.CancelAfter(15_000);
        using var id=await invite.Exchange(peer.GetStream(),host,pairing,timeout.Token);
        using var tls=await id.Authenticate(peer.GetStream(),timeout.Token);
        using var ws=await Protocol.Upgrade(tls,port,timeout.Token,local.Ip.ToString());
        end.Token.ThrowIfCancellationRequested();
        var p=new Protocol(ws,host,Epoch,pairing,report,mode,target,minutes);
        protocol=p;
        return await p.Run(end.Token);
    }

    private static string GetHost()
    {
        var path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DSH.Link.Preview");
        Directory.CreateDirectory(path);
        string file = Path.Combine(path, "host-id.txt");
        if (!File.Exists(file))
        {
            using var writer = new StreamWriter(new FileStream(file, FileMode.CreateNew, FileAccess.Write, FileShare.None));
            writer.Write(Protocol.RandomId());
        }
        string id = File.ReadAllText(file);
        Protocol.Require(Protocol.Id(id));
        return id;
    }
}
