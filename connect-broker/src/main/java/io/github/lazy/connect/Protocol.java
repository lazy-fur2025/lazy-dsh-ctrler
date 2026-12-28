package io.github.lazy.connect;

import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Socket;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLSocket;

import static io.github.lazy.connect.Wire.check;

final class Protocol implements Runnable {
    static final int PAIR_MS=300_000, APPROVAL_MS=180_000;
    interface Ui {
        void update(Protocol source, String stage, String code, String host, long until);
        void finished(Protocol source, String reason);
        void picture(Protocol source, String frame, String result, byte[] jpeg, int width, int height);
    }
    private final Lan lan;
    final int mode;
    volatile int minutes;
    private long sequence;
    private volatile long inFlight;
    private volatile String displayed="";
    private volatile boolean waitingImage;
    private final AtomicBoolean sending=new AtomicBoolean();

    // No action queue. One response is required before another gesture can be submitted.
    boolean extendedInput(){return lan!=null && mode>0 && lan.extendedInput;}
    boolean request(String id,String origin,String kind,int x,int y,String text) {
        if ("backspace".equals(kind) && (!extendedInput() || !"manual".equals(origin) || x!=0 || y!=0 || !text.isEmpty())) return false;
        if ("text".equals(kind) && !(extendedInput() && "manual".equals(origin)
                ? ManualInput.printable(text) : Suggestion.printable(text))) return false;
        if (mode==0 || stopped.get() || !active || waitingImage || now()>=deadline ||
                (!"refresh".equals(kind) && (!displayed.equals(id)||!validId(id))) ||
                !sending.compareAndSet(false,true)) return false;
        long serial=++sequence;
        inFlight=serial;
        waitingImage=true;
        CompletableFuture.runAsync(()-> {
            try {
                send(message("WINDOW_REQUEST").put("authorization_id",auth).put("host_session_id",remoteSession)
                    .put("op_seq",serial).put("frame_id",id).put("source",origin)
                    .put("kind",kind).put("x",x).put("y",y).put("text",text));
            } catch (Exception e) { close(); }
            finally { sending.set(false); }
        });
        return true;
    }

    private void onPicture(JSONObject response) throws Exception {
        shape(response,"WINDOW_RESULT",11);
        check(mode!=0 && waitingImage && Long.valueOf(inFlight).equals(response.get("op_seq")));
        String handle=response.getString("frame_id"), result=response.getString("result");
        check(result.matches("live|submitted|paused|stale|blocked"));
        int size=Math.toIntExact((Long)response.get("bytes"));
        int width=Math.toIntExact((Long)response.get("width")),height=Math.toIntExact((Long)response.get("height"));
        byte[] bytes=null;
        if (size==0) check(width==0 && height==0 && handle.isEmpty() && !"live".equals(result));
        else {
            check(validId(handle) && width>0 && height>0 && width<=1280 && height<=1280 && size<=400000);
            bytes=wire.jpeg(size);
            android.graphics.BitmapFactory.Options opt=new android.graphics.BitmapFactory.Options();
            opt.inJustDecodeBounds=true;
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length,opt);
            check(opt.outWidth==width && opt.outHeight==height && "image/jpeg".equals(opt.outMimeType));
        }
        live();
        displayed=handle;
        waitingImage=false;
        ui.picture(this, handle, result, bytes, width, height);
    }

    private final Ui ui;
    private final String request = id(), session = id();
    private final CompletableFuture<Boolean> approved = new CompletableFuture<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile UsbPairing.Window window;
    private volatile Socket socket;
    private volatile Wire wire;
    private volatile long deadline;
    private volatile boolean active;
    private String connection, auth, remoteSession;
    private String phase = "pair";
    private final HashSet<String> challenges = new HashSet<>();

    Protocol(Ui ui, Lan lan) { this.ui = ui; this.lan=lan; mode=lan==null?0:lan.mode; minutes=lan==null?0:lan.minutes; }

    static long now() { return SystemClock.elapsedRealtime(); }

    static String id() {
        byte[] bytes = new byte[16];
        Wire.random.nextBytes(bytes);
        StringBuilder s = new StringBuilder(32);
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
        return s.toString();
    }

    static boolean validId(String s) { return s != null && s.matches("[0-9a-f]{32}"); }

    void confirm() {
        if (!stopped.get() && now() < deadline) approved.complete(true);
    }

    void stop() {
        if (!stopped.compareAndSet(false, true)) return;
        approved.cancel(false);
        UsbPairing.Window w = window;
        if (w != null) w.close();
        // Local UI stops immediately. A bounded best-effort revoke precedes closing the socket.
        if (active && wire != null) {
            new Thread(() -> {
                try { wire.send(message("REVOKE").put("authorization_id", auth)); }
                catch (Exception ignored) {}
                finally { close(); }
            }, "Link-revoke").start();
            CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS).execute(this::close);
        } else {
            new Thread(this::close, "Link-stop").start();
        }
    }

    private void close() {
        try { Socket current = socket; if (current != null) current.close(); }
        catch (IOException ignored) {}
    }

    private void live() throws IOException { check(!stopped.get() && now() < deadline); }

    private JSONObject message(String type) throws Exception {
        JSONObject o = new JSONObject().put("version", 1).put("type", type);
        if (connection != null) o.put("connection_id", connection);
        return o;
    }

    private void send(JSONObject o) throws Exception {
        live();
        wire.send(o);
    }

    private JSONObject read() throws Exception {
        live();
        JSONObject msg = wire.receive();
        live();
        check(Long.valueOf(1).equals(msg.get("version")));
        if (connection != null) match(msg, "connection_id", connection);
        return msg;
    }

    private static void match(JSONObject obj, String key, String expected) throws Exception {
        check(expected.equals(obj.get(key)));
    }

    private static void shape(JSONObject msg, String type, int fields) throws Exception {
        match(msg, "type", type);
        check(msg.length() == fields);
    }

    private static String token(JSONObject msg, String key) throws Exception {
        Object s = msg.get(key);
        check(s instanceof String && validId((String)s));
        return (String)s;
    }

    private void checkScope(JSONObject o) throws Exception {
        match(o, "session_id", session);
        match(o, "origin", "NATIVE_UI_USER");
        JSONArray roles = o.getJSONArray("permissions");
        String[] required = Lan.rights(mode);
        check(roles.length()==required.length && o.getJSONObject("scope").length()==0);
        for (int i=0;i<roles.length();i++) check(required[i].equals(roles.get(i)));
    }

    @Override public void run() {
        String result = "stopped";
        try (LinkIdentity identity = new LinkIdentity()) {
            if (stopped.get()) return;
            String[] p;
            String address="127.0.0.1";
            Socket raw=null;
            if (lan!=null) {
                deadline=now()+13_000;
                ui.update(this,phase,"","",deadline);
                address=lan.address;
                raw=new Socket(java.net.Proxy.NO_PROXY);
                socket=raw;
                live();
                p=lan.exchange(raw,identity.publicKey());
                lan.close();
            } else try (UsbPairing.Window w = new UsbPairing.Window(identity.publicKey())) {
                window = w;
                deadline = w.deadline;
                live();
                ui.update(this, "pair", "", "", deadline);
                p = w.certificates.get(PAIR_MS, TimeUnit.MILLISECONDS);
            }
            live();
            phase = "tls";
            deadline = now() + 12_000;
            ui.update(this, phase, "", "", deadline);
            int port = Integer.parseInt(p[1]);
            try (SSLSocket ssl = identity.socket(p,raw,address,port)) {
                socket = ssl;
                live();
                LinkIdentity.authenticate(ssl, port);
                wire = new Wire(ssl, port,address,lan!=null);
                result = authorize(ssl, p[2], p[3]);
            }
        } catch (Exception e) {
            result = now() >= deadline && deadline != 0 ? "expired" : phase + "_error";
        } finally {
            close();
            if (lan!=null) lan.close();
            if (!stopped.get()) ui.finished(this, result);
        }
    }

    private String authorize(SSLSocket ssl, String host, String pairing) throws Exception {
        send(message("HELLO").put("host_id", host));
        JSONObject hello = read();
        shape(hello, "HELLO_OK", 6);
        match(hello, "host_id", host);
        match(hello, "pairing_id", pairing);
        connection = token(hello, "connection_id");
        String epoch = token(hello, "host_epoch");
        send(message("AUTH_REQUEST").put("request_id", request).put("session_id", session)
                .put("origin", "NATIVE_UI_USER").put("permissions", new JSONArray(Lan.rights(mode)))
                .put("scope", new JSONObject()));
        JSONObject challenge = read();
        shape(challenge, "AUTH_CHALLENGE", 8);
        int agreed=Math.toIntExact((Long)challenge.get("session_minutes"));
        check((agreed==15 || agreed==30 || agreed==60) && (lan==null || agreed==lan.minutes));
        minutes=agreed;
        long lifetime=minutes*60_000L;
        match(challenge, "request_id", request);
        JSONObject snapshot = challenge.getJSONObject("request_snapshot");
        check(snapshot.length() == 4);
        checkScope(snapshot);
        String nonce = token(challenge, "nonce");
        String code = nonce.substring(0, 4).toUpperCase(Locale.ROOT) + "  " + nonce.substring(4, 8).toUpperCase(Locale.ROOT);
        phase = "pending";
        check(challenge.get("approval_expires_at") instanceof Long);
        long remaining = challenge.getLong("approval_expires_at") - System.currentTimeMillis();
        check(remaining > 0 && remaining <= APPROVAL_MS+15_000);
        deadline = now() + Math.min(APPROVAL_MS, remaining);
        ui.update(this, "verify", code, lan==null?host:lan.address, deadline);
        // The reader stays live while a human reviews the code. A PC denial/close ends the prompt.
        CompletableFuture<Void> sent = approved.thenRunAsync(() -> {
            try {
                send(message("AUTH_CONFIRM").put("request_id", request).put("nonce", nonce));
            } catch (Exception failure) { close(); throw new CompletionException(failure); }
        });
        ssl.setSoTimeout((int)Math.max(1, deadline - now()));
        JSONObject grant = read();
        if ("AUTH_DENIED".equals(grant.opt("type"))) {
            shape(grant, "AUTH_DENIED", 5);
            match(grant, "request_id", request);
            return "denied";
        }
        check(approved.isDone() && !approved.isCancelled());
        sent.get(1, TimeUnit.SECONDS);
        shape(grant, "AUTH_GRANTED", 4);
        JSONObject a = grant.getJSONObject("authorization");
        check(a.length() == 13);
        checkScope(a);
        match(a, "host_id", host);
        match(a, "host_epoch", epoch);
        match(a, "pairing_id", pairing);
        match(a, "connection_id", connection);
        match(a, "revocation_status", "ISSUED");
        check(Long.valueOf(1).equals(a.get("state_revision")));
        check(a.get("issued_at") instanceof Long && a.get("expires_at") instanceof Long);
        long issued = a.getLong("issued_at"), expires = a.getLong("expires_at");
        long left = expires - System.currentTimeMillis();
        check(expires > issued && expires - issued == lifetime && left > 0 && left <= lifetime+15_000);
        auth = token(a, "authorization_id");
        deadline = now() + Math.min(15_000, left);
        ssl.setSoTimeout(6000);
        send(message("AUTH_ACTIVATE").put("authorization_id", auth).put("state_revision", 1).put("session_id", session));
        JSONObject ack = read();
        shape(ack, "AUTH_ACTIVE", 6);
        match(ack, "authorization_id", auth);
        check(Long.valueOf(2).equals(ack.get("state_revision")));
        remoteSession = token(ack, "host_session_id");
        long hardEnd = now() + Math.min(lifetime, expires - System.currentTimeMillis());
        phase = "active";
        active = true;
        deadline = Math.min(hardEnd, now() + 6000);
        ui.update(this, phase, "", host, hardEnd);
        for (;;) {
            JSONObject ping = read();
            match(ping, "authorization_id", auth);
            match(ping, "host_session_id", remoteSession);
            if ("WINDOW_RESULT".equals(ping.opt("type"))) {
                onPicture(ping);
                continue;
            }
            if ("AUTH_STATE".equals(ping.opt("type"))) {
                shape(ping, "AUTH_STATE", 10);
                check(Long.valueOf(3).equals(ping.get("state_revision")) && Boolean.TRUE.equals(ping.get("fenced")));
                match(ping, "cleanup_status", "COMPLETE");
                match(ping, "revocation_status", "REVOKED");
                match(ping, "reason", "REVOKED");
                return "remote_stop";
            }
            shape(ping, "LIVENESS_CHALLENGE", 6);
            String id = token(ping, "challenge_id");
            check(challenges.size() < minutes*30+12 && challenges.add(id));
            send(message("LIVENESS_RESPONSE").put("authorization_id", auth)
                    .put("host_session_id", remoteSession).put("challenge_id", id));
            deadline = Math.min(hardEnd, now() + 6000);
        }
    }
}
