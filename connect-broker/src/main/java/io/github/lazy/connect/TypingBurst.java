package io.github.lazy.connect;

// Coalesce adjacent IME commits only while the same image is displayed.
// Consumed once, even on rejection. Nothing is sent on focus loss or shutdown.
final class TypingBurst {
    static final long IDLE_MS=200, MAX_MS=800;
    private final StringBuilder value=new StringBuilder();
    private String frame="";
    private long start;
    boolean active(){return value.length()>0;}
    boolean matches(String id){return active() && frame.equals(id);}
    boolean append(String id,String s,long now){
        if (id==null || id.isEmpty() || !ManualInput.printable(s) ||
                value.length()+s.length()>100 || active() && (!matches(id) || now-start>=MAX_MS)){
            clear();return false;
        }
        if (!active()){frame=id;start=now;}
        value.append(s);
        return true;
    }
    long delay(long now){return Math.max(0,Math.min(IDLE_MS,start+MAX_MS-now));}
    boolean erase(){
        if (!active()) return false;
        android.icu.text.BreakIterator it=android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT);
        it.setText(value.toString());
        value.setLength(Math.max(0,it.preceding(value.length())));
        if(!active()) clear();
        return true;
    }
    String take(String id,long now){
        String result=matches(id) && now>=start && now-start<=MAX_MS+200 ? value.toString() : "";
        clear();
        return result;
    }
    void clear(){value.setLength(0);frame="";start=0;}
}
