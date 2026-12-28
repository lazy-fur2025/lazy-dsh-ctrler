package io.github.lazy.connect;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.StringReader;
import java.util.*;
import static io.github.lazy.connect.Wire.check;

// Decode an untrusted model answer as data, never as calls to the Link protocol.
final class Suggestion {
    String kind, text, note;
    int x, y;
    static boolean printable(String s) {
        if (s==null || s.length()>100) return false;
        for (char c:s.toCharArray()) if (Character.isISOControl(c) || Character.isSurrogate(c) ||
                (c>=0x2028 && c<=0x202e) || (c>=0x2066 && c<=0x2069)) return false;
        return true;
    }
    static Suggestion parse(String json) throws Exception {
        Suggestion r=new Suggestion();
        Set<String> fields=new HashSet<>(Arrays.asList("kind","x","y","text","note"));
        try(JsonReader in=new JsonReader(new StringReader(json))) {
            in.beginObject();
            while (in.hasNext()) {
                String name=in.nextName();
                check(fields.remove(name));
                if (name.equals("x") || name.equals("y")) {
                    check(in.peek()==JsonToken.NUMBER);
                    String n=in.nextString();
                    check(n.matches("0|[1-9][0-9]{0,2}|1000"));
                    if (name.equals("x")) r.x=Integer.parseInt(n); else r.y=Integer.parseInt(n);
                } else {
                    check(in.peek()==JsonToken.STRING);
                    String s=in.nextString();
                    if (name.equals("kind")) r.kind=s;
                    else if (name.equals("note")) r.note=s;
                    else r.text=s;
                }
            }
            in.endObject();
            check(fields.isEmpty() && in.peek()==JsonToken.END_DOCUMENT);
        }
        check(r.kind.matches("none|click|up|down|text") && printable(r.text)
            && r.note.length()<=210 && !r.note.matches("(?s).*[\\p{Cc}\\p{Cf}].*"));
        check("text".equals(r.kind) != r.text.isEmpty());
        if ("text".equals(r.kind) || "none".equals(r.kind)) check(r.x==0 && r.y==0);
        return r;
    }
}
