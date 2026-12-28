package io.github.lazy.connect;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

// A short-lived mailbox for public certificates over an already authorized USB debugging link.
// It has no operation for consent, signing, screen data, or opening a socket.
public final class UsbPairing extends ContentProvider {
    private static final AtomicReference<Window> window = new AtomicReference<>();

    static final class Window implements AutoCloseable {
        final String id = Protocol.id();
        final long deadline = SystemClock.elapsedRealtime() + Protocol.PAIR_MS;
        final String publicKey;
        final CompletableFuture<String[]> certificates = new CompletableFuture<>();

        Window(byte[] spki) {
            publicKey = Base64.encodeToString(spki, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE);
            if (!window.compareAndSet(null, this)) throw new IllegalStateException();
        }

        @Override public void close() {
            window.compareAndSet(this, null);
            certificates.cancel(false);
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != 2000) throw new SecurityException("USB shell required");
        Window w = window.get();
        if (w == null || SystemClock.elapsedRealtime() >= w.deadline) return result("IDLE");
        if ("hello".equals(method) && arg == null)
            return result("USB1." + w.id + "." + w.publicKey);
        if (!"pair".equals(method) || arg == null || arg.length() > 5000) return result("REJECT");
        String[] p = arg.split("[.]", -1);
        if (p.length != 7 || !p[0].equals(w.id) || !p[1].matches("[1-6][0-9]{4}")
                || Integer.parseInt(p[1]) > 65535 || Integer.parseInt(p[1]) < 49152
                || !Protocol.validId(p[2]) || !Protocol.validId(p[3])) return result("REJECT");
        for (int i = 4; i <= 6; i++)
            if (!p[i].matches("[A-Za-z0-9_-]{128,1500}")) return result("REJECT");
        return result(window.compareAndSet(w, null) && w.certificates.complete(p) ? "PAIRED" : "REJECT");
    }

    private static Bundle result(String value) {
        Bundle b = new Bundle();
        b.putString("link", value);
        return b;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] args, String order) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
}
