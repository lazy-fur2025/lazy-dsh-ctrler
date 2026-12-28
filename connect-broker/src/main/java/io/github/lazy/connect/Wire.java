package io.github.lazy.connect;

import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

import javax.net.ssl.SSLSocket;

// Deliberately small RFC 6455 profile. One complete, uncompressed text frame per message.
final class Wire {
    static final String NAME = "dsh-remote-v1";
    static final SecureRandom random = new SecureRandom();
    private final DataInputStream input;
    private final OutputStream output;

    Wire(SSLSocket socket, int port, String host, boolean lan) throws Exception {
        String profile = lan ? "dsh-window-v2" : NAME;
        input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        output = socket.getOutputStream();
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String key = Base64.encodeToString(bytes, Base64.NO_WRAP);
        String request = "GET /connect HTTP/1.1\r\nHost: " + host + ":" + port +
                "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n" +
                "Sec-WebSocket-Protocol: " + profile + "\r\nSec-WebSocket-Key: " + key + "\r\n\r\n";
        output.write(request.getBytes(StandardCharsets.US_ASCII));
        output.flush();
        StringBuilder header = new StringBuilder();
        while (header.length() < 2048 && !header.toString().endsWith("\r\n\r\n"))
            header.append((char)input.readUnsignedByte());
        // RFC 6455 upgrade proof, the TLS session has already authenticated both parties.
        String accepted = Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)), Base64.NO_WRAP);
        String expected = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Protocol: " + profile + "\r\nSec-WebSocket-Accept: " + accepted + "\r\n\r\n";
        check(expected.contentEquals(header));
    }

    static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("Invalid CONNECT message");
    }

    synchronized void send(JSONObject message) throws Exception {
        byte[] payload = message.toString().getBytes(StandardCharsets.UTF_8);
        check(payload.length <= 4096);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x81);
        if (payload.length < 126) frame.write(0x80 | payload.length);
        else {
            frame.write(0xfe);
            frame.write(payload.length >>> 8);
            frame.write(payload.length);
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < payload.length; i++) frame.write(payload[i] ^ mask[i & 3]);
        output.write(frame.toByteArray());
        output.flush();
    }

    byte[] jpeg(int size) throws Exception {
        check(size > 0 && size <= 512 * 1024 && input.readUnsignedByte() == 0x82);
        int len = input.readUnsignedByte();
        if (len == 127) check(input.readLong() == size && size > 65535);
        else if (len == 126) check(input.readUnsignedShort() == size && size >= 126);
        else check(len == size && len < 126);
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return bytes;
    }

    JSONObject receive() throws Exception {
        int head = input.readUnsignedByte();
        if (head == 0x88) throw new EOFException();
        check(head == 0x81);
        int len = input.readUnsignedByte();
        check(len <= 126);
        if (len == 126) {
            len = input.readUnsignedShort();
            check(len >= 126);
        }
        check(len > 0 && len <= 4096);
        byte[] bytes = new byte[len];
        input.readFully(bytes);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            JSONObject obj = object(reader, 0);
            check(reader.peek() == JsonToken.END_DOCUMENT);
            return obj;
        }
    }

    private static JSONObject object(JsonReader r, int depth) throws Exception {
        check(depth <= 3);
        r.beginObject();
        JSONObject o = new JSONObject();
        while (r.hasNext()) {
            String name = r.nextName();
            check(!o.has(name) && o.length() < 24);
            switch (r.peek()) {
                case STRING: o.put(name, r.nextString()); break;
                case BEGIN_OBJECT: o.put(name, object(r, depth + 1)); break;
                case BOOLEAN: o.put(name, r.nextBoolean()); break;
                case NUMBER:
                    String number = r.nextString();
                    check(number.matches("0|[1-9][0-9]{0,15}"));
                    long value = Long.parseLong(number);
                    check(value <= 9007199254740991L);
                    o.put(name, value);
                    break;
                case BEGIN_ARRAY:
                    r.beginArray();
                    JSONArray list = new JSONArray();
                    while (r.hasNext()) {
                        check(r.peek() == JsonToken.STRING && list.length() < 5);
                        list.put(r.nextString());
                    }
                    o.put(name, list);
                    r.endArray();
                    break;
                default: throw new IOException();
            }
        }
        r.endObject();
        return o;
    }
}
