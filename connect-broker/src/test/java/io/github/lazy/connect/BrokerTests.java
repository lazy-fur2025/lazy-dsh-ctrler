package io.github.lazy.connect;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36,manifest=Config.NONE)
public final class BrokerTests {
    @Test public void preciseScopes() {
        assertArrayEquals(new String[]{"REMOTE_CONNECT"},Lan.rights(0));
        assertArrayEquals(new String[]{"REMOTE_CONNECT","REMOTE_VIEW","REMOTE_MOUSE","REMOTE_KEYBOARD"},Lan.rights(1));
        assertEquals("REMOTE_AGENT_VISION",Lan.rights(2)[4]);
        assertThrows(IllegalArgumentException.class,()->Lan.rights(3));
        assertEquals(300_000,Protocol.PAIR_MS);
        assertEquals(180_000,Protocol.APPROVAL_MS);
    }
    @Test public void oneSuggestion() throws Exception {
        Suggestion s=Suggestion.parse("{\"kind\":\"click\",\"x\":15,\"y\":700,\"text\":\"\",\"note\":\"点击图标\"}");
        assertEquals(15,s.x); assertEquals(700,s.y);
        assertEquals("click",s.kind);
        var t=Suggestion.parse("{\"kind\":\"text\",\"x\":0,\"y\":0,\"text\":\"你好\",\"note\":\"输入\"}");
        assertEquals("你好",t.text);
    }
    @Test public void rejectUntrustedModelFields() {
        for(String invalid:new String[]{
            "{\"kind\":\"text\",\"x\":0,\"y\":0,\"text\":\"evil\\n\",\"note\":\"bad\"}",
            "{\"kind\":\"enter\",\"x\":1,\"y\":0,\"text\":\"\",\"note\":\"bad\"}",
            "{\"kind\":\"click\",\"x\":1,\"x\":2,\"y\":0,\"text\":\"\",\"note\":\"bad\"}",
            "{\"kind\":\"up\",\"x\":1,\"y\":0,\"text\":\"\",\"note\":\"bad\",\"extra\":true}",
            "{\"kind\":\"text\",\"x\":0,\"y\":0,\"text\":\"\",\"note\":\"bad\"}",
            "{\"kind\":\"click\",\"x\":1001,\"y\":1,\"text\":\"\",\"note\":\"bad\"}",
            "{\"kind\":\"click\",\"x\":42.5,\"y\":1,\"text\":\"\",\"note\":\"bad\"}",
            "{\"kind\":\"click\",\"x\":42,\"y\":1,\"text\":\"\",\"note\":\"bad\"}{}",
            "{\"kind\":\"click\",\"x\":42,\"y\":1,\"text\":\"\",\"note\":\"bad\\u202e\"}",
            "[{\"kind\":\"click\",\"x\":1,\"y\":0,\"text\":\"\",\"note\":\"bad\"}]"})
                assertThrows(Exception.class,()->Suggestion.parse(invalid));
    }
    @Test public void printableTextOnly() {
        assertTrue(Suggestion.printable("普通文本 ABC"));
        assertFalse(Suggestion.printable("\u001b"));
        assertFalse(Suggestion.printable("abc\rdef"));
        assertFalse(Suggestion.printable("a".repeat(101)));
    }
}
