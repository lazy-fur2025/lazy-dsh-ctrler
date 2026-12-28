package io.github.lazy.connect;

import android.net.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static io.github.lazy.connect.Wire.check;

final class Lan implements AutoCloseable {
    final String address;
    final int mode, port, minutes;
    final boolean extendedInput;
    private final String prefix;
    private final byte[] key = new byte[32];
    private final Network network;
    private final InetAddress ip;

    static String[] rights(int mode) {
        if (mode == 2) return new String[]{"REMOTE_CONNECT","REMOTE_VIEW","REMOTE_MOUSE","REMOTE_KEYBOARD","REMOTE_AGENT_VISION"};
        if (mode == 1) return new String[]{"REMOTE_CONNECT","REMOTE_VIEW","REMOTE_MOUSE","REMOTE_KEYBOARD"};
        if (mode == 0) return new String[]{"REMOTE_CONNECT"};
        throw new IllegalArgumentException();
    }

    Lan(ConnectivityManager cm, String qr) throws Exception {
        check(qr.length() < 110);
        String[] pieces = qr.split("\\|",-1);
        extendedInput="DSH3".equals(pieces[0]);
        check(pieces.length == 6 && (extendedInput || "DSH2".equals(pieces[0])) && pieces[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
                && pieces[2].matches("[456][0-9]{4}") && pieces[3].matches("[012]") && pieces[4].matches("15|30|60") && pieces[5].matches("[0-9a-f]{64}"));
        address = pieces[1];
        mode = Integer.parseInt(pieces[3]);
        minutes = Integer.parseInt(pieces[4]);
        port = Integer.parseInt(pieces[2]);
        check(port >= 49152 && port <= 65535);
        ip = InetAddresses.parseNumericAddress(address);
        check(ip instanceof Inet4Address && ip.isSiteLocalAddress() && address.equals(ip.getHostAddress()));
        prefix = qr.substring(0,qr.lastIndexOf('|'));
        network = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        LinkProperties props = cm.getLinkProperties(network);
        check(network != null && caps != null && props != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        boolean local = false;
        for (LinkAddress link : props.getLinkAddresses()) {
            if (!(link.getAddress() instanceof Inet4Address) || link.getPrefixLength()<8 || link.getPrefixLength()>30) continue;
            int mask = -1 << (32-link.getPrefixLength());
            int phone = java.nio.ByteBuffer.wrap(link.getAddress().getAddress()).getInt();
            int host = java.nio.ByteBuffer.wrap(ip.getAddress()).getInt();
            if ((phone & mask)==(host & mask) && phone!=host && (host & ~mask)!=0 && (host & ~mask)!=~mask) local=true;
        }
        check(local);
        for (int i=0;i<32;i++) key[i]=(byte)Integer.parseInt(pieces[5].substring(i*2,i*2+2),16);
    }

    private byte[] mac(String text) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(key,"HmacSHA256"));
        return hmac.doFinal(text.getBytes(StandardCharsets.US_ASCII));
    }

    String[] exchange(Socket raw, byte[] publicKey) throws Exception {
        check(publicKey.length == 91);
        network.bindSocket(raw);
        raw.connect(new InetSocketAddress(ip,port),5000);
        raw.setSoTimeout(6500);
        raw.setTcpNoDelay(true);
        String transcript = prefix + "|" + Base64.encodeToString(publicKey,Base64.NO_WRAP);
        OutputStream send=raw.getOutputStream();
        send.write(publicKey);
        send.write(mac("phone|"+transcript));
        send.flush();
        DataInputStream in=new DataInputStream(raw.getInputStream());
        int n=in.readUnsignedShort();
        check(n>=450 && n<=5000);
        byte[] payload=new byte[n], tag=new byte[32];
        in.readFully(payload);
        in.readFully(tag);
        String text=new String(payload, StandardCharsets.US_ASCII);
        check(MessageDigest.isEqual(mac("pc|"+transcript+"|"+text),tag));
        String[] fields=text.split("\\|",-1);
        check(fields.length==5 && Protocol.validId(fields[0]) && Protocol.validId(fields[1]));
        for (int i=2;i<5;i++) check(fields[i].matches("[A-Za-z0-9_-]{128,1500}"));
        return new String[]{"LAN2",Integer.toString(port),fields[0],fields[1],fields[2],fields[3],fields[4]};
    }

    @Override public void close() { Arrays.fill(key,(byte)0); }
}
