using System.Net;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace Dsh.Link;

// One disposable CA and two leaf certificates per pairing. The phone sends only its SPKI.
internal sealed class Identity : IDisposable
{
    internal X509Certificate2 Root { get; }
    internal X509Certificate2 Server { get; }
    internal X509Certificate2 Client { get; }
    private readonly CngKey hostKey;
    private readonly DateTimeOffset created = DateTimeOffset.UtcNow;

    private readonly IPAddress address;

    internal Identity(byte[] spki, IPAddress? selected = null)
    {
        address = selected ?? IPAddress.Loopback;
        using var phone = ECDsa.Create();
        phone.ImportSubjectPublicKeyInfo(spki, out int used);
        if (used != spki.Length || phone.ExportParameters(false).Curve.Oid.Value != "1.2.840.10045.3.1.7")
            throw new CryptographicException("Unsupported phone key");
        using var authority = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var root = new CertificateRequest("CN=DSH Link temporary CA", authority, HashAlgorithmName.SHA256);
        root.CertificateExtensions.Add(new X509BasicConstraintsExtension(true, false, 0, true));
        root.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.KeyCertSign, true));
        using var signer = root.CreateSelfSigned(created.AddMinutes(-2), created.AddMinutes(85));
        Root = X509CertificateLoader.LoadCertificate(signer.RawData);
        Client = Issue(signer, phone, false);
        // Schannel requires a named user key. Only this single-use non-exportable key is deleted.
        hostKey = CngKey.Create(CngAlgorithm.ECDsaP256, "DSH.Link." + Protocol.RandomId(),
            new CngKeyCreationParameters {
                Provider = CngProvider.MicrosoftSoftwareKeyStorageProvider,
                ExportPolicy = CngExportPolicies.None, KeyUsage = CngKeyUsages.Signing
            });
        try
        {
            using var key = new ECDsaCng(hostKey);
            using var cert = Issue(signer, key, true);
            Server = cert.CopyWithPrivateKey(key);
        }
        catch { hostKey.Delete(); throw; }
    }

    private X509Certificate2 Issue(X509Certificate2 signer, ECDsa key, bool server)
    {
        var req = new CertificateRequest(server ? "CN=DSH Link Windows" : "CN=DSH Link Android", key, HashAlgorithmName.SHA256);
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, true));
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(new OidCollection {
            new(server ? "1.3.6.1.5.5.7.3.1" : "1.3.6.1.5.5.7.3.2")
        }, true));
        if (server)
        {
            var san = new SubjectAlternativeNameBuilder();
            san.AddIpAddress(address);
            req.CertificateExtensions.Add(san.Build());
        }
        return req.Create(signer, created.AddMinutes(-1), created.AddMinutes(75), RandomNumberGenerator.GetBytes(16));
    }

    internal async Task<SslStream> Authenticate(Stream transport, CancellationToken ct)
    {
        bool verified = false;
        var tls = new SslStream(transport, false, (_, presented, _, _) =>
        {
            if (presented is null) return false;
            using var cert = X509CertificateLoader.LoadCertificate(presented.GetRawCertData());
            if (!CryptographicOperations.FixedTimeEquals(cert.GetCertHash(HashAlgorithmName.SHA256),
                    Client.GetCertHash(HashAlgorithmName.SHA256))) return false;
            using var chain = new X509Chain();
            chain.ChainPolicy.TrustMode = X509ChainTrustMode.CustomRootTrust;
            chain.ChainPolicy.CustomTrustStore.Add(Root);
            chain.ChainPolicy.RevocationMode = X509RevocationMode.NoCheck; // This one-shot CA has no online CRL.
            chain.ChainPolicy.DisableCertificateDownloads = true;
            chain.ChainPolicy.ApplicationPolicy.Add(new Oid("1.3.6.1.5.5.7.3.2"));
            return verified = chain.Build(cert);
        });
        try
        {
            await tls.AuthenticateAsServerAsync(new SslServerAuthenticationOptions {
                ServerCertificateContext = SslStreamCertificateContext.Create(Server, [Root], offline: true),
                ClientCertificateRequired = true, AllowTlsResume = false,
                EnabledSslProtocols = SslProtocols.Tls13,
                CertificateRevocationCheckMode = X509RevocationMode.NoCheck
            }, ct);
            if (!verified || !tls.IsMutuallyAuthenticated || tls.SslProtocol != SslProtocols.Tls13 ||
                tls.NegotiatedCipherSuite is not (TlsCipherSuite.TLS_AES_128_GCM_SHA256 or TlsCipherSuite.TLS_AES_256_GCM_SHA384))
                throw new AuthenticationException("TLS profile");
            return tls;
        }
        catch { tls.Dispose(); throw; }
    }

    public void Dispose()
    {
        Server.Dispose();
        Client.Dispose();
        Root.Dispose();
        try { hostKey.Delete(); } finally { hostKey.Dispose(); }
    }
}
