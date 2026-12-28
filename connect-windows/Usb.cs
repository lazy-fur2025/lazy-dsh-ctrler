using System.Diagnostics;
using System.Text.RegularExpressions;

namespace Dsh.Link;

// Uses only the selected USB transport. No network ADB, app automation or general command API.
internal sealed partial class Usb(string adb) : IAsyncDisposable
{
    private string? mapping;
    private string? transport;

    internal static string? FindAdb()
    {
        string? path = Environment.GetEnvironmentVariable("ANDROID_HOME");
        var paths = new[] {
            path is null ? null : Path.Combine(path, "platform-tools", "adb.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "Android","Sdk","platform-tools","adb.exe")
        };
        return paths.FirstOrDefault(p => p != null && Path.IsPathFullyQualified(p) && File.Exists(p));
    }

    private async Task<string> Run(CancellationToken ct, params string[] args)
    {
        var start = new ProcessStartInfo(adb) {
            UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true
        };
        if (transport != null) { start.ArgumentList.Add("-t"); start.ArgumentList.Add(transport); }
        foreach (string arg in args) start.ArgumentList.Add(arg);
        using var process = Process.Start(start) ?? throw new IOException("无法启动 ADB");
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(7));
        using var registration = timeout.Token.Register(() => {
            try { if (!process.HasExited) process.Kill(); } catch (Exception) { }
        });
        var stdout = process.StandardOutput.ReadToEndAsync();
        var stderr = process.StandardError.ReadToEndAsync();
        await process.WaitForExitAsync(timeout.Token);
        string value = (await stdout).Trim();
        await stderr;
        if (process.ExitCode != 0) throw new IOException("USB 调试不可用。请检查手机上的授权提示和数据线。");
        return value;
    }

    private async Task<string> Exchange(CancellationToken ct, string method, string? payload = null)
    {
        List<string> args = ["shell", "content", "call", "--uri", "content://io.github.lazy.connect.usb",
            "--method", method];
        if (payload != null) { args.Add("--arg"); args.Add(payload); }
        string result = await Run(ct, [..args]);
        Match response = Reply().Match(result);
        if (!response.Success) throw new IOException("请先安装配套组件，并打开手机上的「连接电脑」。");
        return response.Groups[1].Value;
    }

    internal async Task<(string Ticket, byte[] PublicKey)> WaitForPhone(CancellationToken ct)
    {
        // -d selects a physical USB device. Bind all subsequent calls to this transport ID.
        string serial = await Run(ct, "-d", "get-serialno");
        string devices = await Run(ct, "devices", "-l");
        string? selected = devices.Split('\n').SingleOrDefault(line =>
            line.StartsWith(serial, StringComparison.Ordinal) && line.Length > serial.Length &&
            char.IsWhiteSpace(line[serial.Length]) && Regex.IsMatch(line, @"\sdevice\s"));
        var id = Regex.Match(selected ?? "", @"\btransport_id:(\d{1,12})\b");
        if (!id.Success) throw new IOException("请只连接一部已授权的 USB 手机。");
        transport = id.Groups[1].Value;
        while (true)
        {
            string reply = await Exchange(ct, "hello");
            if (reply == "IDLE") { await Task.Delay(900, ct); continue; }
            string[] parts = reply.Split('.');
            if (parts.Length != 3 || parts[0] != "USB1" || !Protocol.Id(parts[1]) || parts[2].Length != 122)
                throw new InvalidDataException("配对信息无效。");
            byte[] publicKey = Convert.FromBase64String(parts[2].Replace('-', '+').Replace('_', '/') + "==");
            return (parts[1], publicKey);
        }
    }

    internal async Task Pair(string ticket, int port, string host, string pairing, Identity id, CancellationToken ct)
    {
        string addr = $"tcp:{port}";
        // Finish the bounded creation call before honouring Cancel, so DisposeAsync can
        // identify and remove a mapping even when cancellation races with ADB.
        ct.ThrowIfCancellationRequested();
        await Run(CancellationToken.None, "reverse", "--no-rebind", addr, addr);
        mapping = addr;
        ct.ThrowIfCancellationRequested();
        static string Der(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        string payload = string.Join('.', ticket, port.ToString(), host, pairing,
            Der(id.Root.RawData), Der(id.Server.RawData), Der(id.Client.RawData));
        if (await Exchange(ct, "pair", payload) != "PAIRED") throw new IOException("手机已取消或配对超时。");
    }

    public async ValueTask DisposeAsync()
    {
        if (mapping is not { } addr) return;
        mapping = null;
        // Don't disturb mappings created by other tools.
        string current = await Run(CancellationToken.None, "reverse", "--list");
        if (current.Split('\n').Any(l => l.Trim().EndsWith(" " + addr + " " + addr, StringComparison.Ordinal)))
            await Run(CancellationToken.None, "reverse", "--remove", addr);
    }

    [GeneratedRegex(@"^Result: Bundle\[\{link=([a-zA-Z0-9_.-]+)\}\]$")]
    private static partial Regex Reply();
}
