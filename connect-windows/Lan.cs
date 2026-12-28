using System.Buffers.Binary;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace Dsh.Link;

internal sealed record LanAddress(string Adapter, IPAddress Ip, int Prefix)
{
    public override string ToString() => $"{Ip}   ·   {Adapter}";
    internal static bool Private(IPAddress ip)
    {
        if (ip.AddressFamily != AddressFamily.InterNetwork) return false;
        var a = ip.GetAddressBytes();
        return a[0] == 10 || a[0] == 172 && a[1] is >= 16 and <= 31 || a[0] == 192 && a[1] == 168;
    }
    internal bool SameLan(IPAddress ip)
    {
        if (!Private(ip) || !Private(Ip) || Ip.Equals(ip) || Prefix is < 8 or > 30) return false;
        uint mask = uint.MaxValue << (32 - Prefix);
        uint a = BinaryPrimitives.ReadUInt32BigEndian(Ip.GetAddressBytes());
        uint b = BinaryPrimitives.ReadUInt32BigEndian(ip.GetAddressBytes());
        return (a & mask) == (b & mask) && (b & ~mask) != 0 && (b & ~mask) != ~mask;
    }
    internal static LanAddress[] Options() => NetworkInterface.GetAllNetworkInterfaces()
        .Where(n => n.OperationalStatus == OperationalStatus.Up &&
            n.NetworkInterfaceType is NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet)
        .SelectMany(n => n.GetIPProperties().UnicastAddresses
            .Where(a => Private(a.Address) && a.PrefixLength is >= 8 and <= 30)
            .Select(a => new LanAddress(n.Name, a.Address, a.PrefixLength)))
        .OrderByDescending(a=>a.Adapter.Equals("WLAN",StringComparison.OrdinalIgnoreCase) || a.Adapter.StartsWith("Wi-Fi",StringComparison.OrdinalIgnoreCase))
        .ThenBy(a => a.Adapter.Contains("virtual",StringComparison.OrdinalIgnoreCase) || a.Adapter.Contains("vEthernet"))
        .ToArray();
}

// This invitation exists in the pairing window only. The secret NEVER crosses the LAN.
// A single TCP connection carries an authenticated exchange of public material then TLS 1.3.
internal sealed class Invitation(IPAddress ip, int port, int mode, int minutes=30) : IDisposable
{
    private readonly byte[] key = RandomNumberGenerator.GetBytes(32);
    // The version is included in the authenticated invitation transcript.
    private readonly string prefix = $"DSH3|{ip}|{port}|{mode}|{minutes}";
    private int used;
    internal string Qr => prefix + "|" + Convert.ToHexStringLower(key);
    private byte[] Mac(string data) => HMACSHA256.HashData(key, Encoding.ASCII.GetBytes(data));
    internal async Task<Identity> Exchange(Stream stream, string host, string pairing, CancellationToken ct)
    {
        Protocol.Require(Interlocked.Exchange(ref used, 1) == 0);
        byte[] request = new byte[91 + 32];
        await stream.ReadExactlyAsync(request, ct);
        string transcript = prefix + "|" + Convert.ToBase64String(request, 0, 91);
        Protocol.Require(CryptographicOperations.FixedTimeEquals(Mac("phone|" + transcript),request.AsSpan(91)));
        var identity = new Identity(request[..91], ip);
        try
        {
            static string Der(byte[] bytes) => Convert.ToBase64String(bytes).TrimEnd('=').Replace('+','-').Replace('/','_');
            string payload = string.Join('|',host,pairing,Der(identity.Root.RawData),Der(identity.Server.RawData),Der(identity.Client.RawData));
            byte[] body = Encoding.ASCII.GetBytes(payload);
            Protocol.Require(body.Length is >= 450 and <= 5000);
            byte[] length = new byte[2];
            BinaryPrimitives.WriteUInt16BigEndian(length,(ushort)body.Length);
            byte[] signature = Mac("pc|" + transcript + "|" + payload);
            await stream.WriteAsync(length,ct);
            await stream.WriteAsync(body,ct);
            await stream.WriteAsync(signature,ct);
            return identity;
        }
        catch { identity.Dispose(); throw; }
        finally { Dispose(); }
    }
    public void Dispose() => CryptographicOperations.ZeroMemory(key);
}
