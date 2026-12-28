// TailRemote web/input-soft-keyboard.js (AGPL-3.0), adapted 2026-12-28.
// Keep Unicode scalar boundaries. Model suggestions use their own stricter parser.
package io.github.lazy.connect;

final class ManualInput {
    private ManualInput(){}
    static boolean printable(String text){
        if(text==null || text.isEmpty() || text.length()>100) return false;
        for(int i=0;i<text.length();){
            int cp=text.codePointAt(i);
            if(cp>=0xd800 && cp<=0xdfff || Character.isISOControl(cp) ||
                    cp>=0x2028 && cp<=0x202e || cp>=0x2066 && cp<=0x2069) return false;
            i+=Character.charCount(cp);
        }
        return true;
    }
    // Manual entry owns its limits. Legacy PC 0.2.2 takes BMP text only;
    // 0.2.5+ takes full Unicode scalar values, including emoji. This stays
    // independent of the model's Suggestion parser.
    static boolean accepts(String text,boolean extendedInput){
        if(text==null || text.isEmpty() || text.length()>100) return false;
        if(extendedInput) return printable(text);
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(Character.isISOControl(c) || Character.isSurrogate(c) ||
                    c>=0x2028 && c<=0x202e || c>=0x2066 && c<=0x2069) return false;
        }
        return true;
    }
}
