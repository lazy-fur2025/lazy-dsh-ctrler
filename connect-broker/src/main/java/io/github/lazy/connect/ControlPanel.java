package io.github.lazy.connect;

import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.concurrent.CompletableFuture;

final class ControlPanel extends LinearLayout {
    private final ConnectActivity owner;
    private final Protocol session;
    private final TextView status, review, hint;
    private final Preview image;
    private final EditText message, goal;
    private final Button ask, upload, run, discard, manual, up, down;
    private final Button mouse, left, keyboard, erase;
    private final VirtualPointer pointer=new VirtualPointer();
    private final KeyboardEntry editor;
    private final DirectInput direct;
    private final KeyboardEntry directEditor;
    private final TypingBurst burst=new TypingBurst();
    private final Runnable flush=this::flushTyping;
    private boolean typing, imeWasShown, sendingDirect, pendingPull;
    private boolean pointerMode;
    private String sendingDraft;
    private final Handler ticker=new Handler(Looper.getMainLooper());
    private String picture="";
    private byte[] jpeg;
    private boolean pending, reviewing;
    private volatile boolean closed;
    private volatile int revision;
    private Suggestion proposal;
    private long submittedAt;
    private final int ink, muted;
    private String t(String cn,String en) { return owner.lang(cn,en); }
    private int dp(int value) { return owner.dp(value); }
    private void add(View v) { LayoutParams p=new LayoutParams(-1,-2); p.topMargin=dp(7); addView(v,p); }
    private TextView note(int size,int color) {
        TextView label=new TextView(owner);
        label.setTextSize(size); label.setTextColor(color);
        label.setPadding(dp(3),dp(3),dp(3),dp(3));
        add(label);
        return label;
    }
    private EditText entry(String label,int length) {
        EditText e=new EditText(owner);
        e.setHint(label); e.setTextSize(15); e.setTextColor(ink); e.setHintTextColor(muted);
        e.setSingleLine(true);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        e.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        e.setSaveEnabled(false);
        add(e); return e;
    }
    private LinearLayout row() { var r=new LinearLayout(owner); add(r); return r; }
    private Button btn(LinearLayout r,String title,Runnable task) {
        Button b=new Button(owner);
        b.setText(title); b.setAllCaps(false); b.setTextSize(14);
        b.setTextColor(Color.WHITE);
        b.setFilterTouchesWhenObscured(true);
        b.setOnClickListener(v->{ if (live()) task.run(); });
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(0xff3156c8); bg.setCornerRadius(dp(12)); b.setBackground(bg);
        b.setPadding(dp(4),dp(8),dp(4),dp(8)); b.setMinHeight(dp(46));
        if (r==this) add(b);
        else {
            LayoutParams p=new LayoutParams(0,-2,1);
            p.setMargins(dp(3),0,dp(3),0);
            r.addView(b,p);
        }
        return b;
    }
    ControlPanel(ConnectActivity a,Protocol p,int color,int subtle) {
        super(a); owner=a; session=p; ink=color; muted=subtle;
        setOrientation(VERTICAL);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        status=note(14,ink);
        status.setText(t("把要操作的窗口切到电脑前台","Bring the shared window to the front on your PC"));
        image=new Preview();
        addView(image,new LayoutParams(-1,dp(225)));
        LinearLayout tools=row();
        mouse=btn(tools,t("虚拟鼠标","Mouse"),this::toggleMouse);
        keyboard=btn(tools,t("键盘直输","Live typing"),this::openKeyboard);
        erase=btn(tools,t("⌫ 退格","⌫ Erase"),this::backspace);
        direct=new DirectInput(owner,new DirectInput.Listener(){
            public boolean accept(String text){return commitTyping(text);}
            public void close(){closeKeyboard();}
            public void localDelete(){
                backspace();
            }
        });
        direct.setTextColor(ink); direct.setHintTextColor(muted);
        direct.setHint(t("直输中 · 选词即写入，勿输密码","Live · commits go to PC. No passwords."));
        direct.setVisibility(GONE); add(direct);
        directEditor=new KeyboardEntry(direct,direct,()->typing && live() && !reviewing && jpeg!=null);
        hint=note(13,muted);
        updateHint();
        LinearLayout r=row();
        left=btn(r,t("左键","Left click"),()->{ if(pointerMode) atPointer("click"); });
        up=btn(r,t("向上滚动","Scroll up"),()->atPointer("up"));
        down=btn(r,t("向下滚动","Scroll down"),()->atPointer("down"));
        message=entry(t("手动输入 · 检查后再写入电脑","Draft · review before sending"),100);
        manual=btn(this,t("输入文字","Type text"),()->{
            String s=message.getText().toString();
            if (ManualInput.accepts(s,session.extendedInput())) gesture("manual","text",0,0,s);
            else status.setText(t("请检查文字长度。表情需要电脑端 0.2.5。","Check length. Emoji require PC 0.2.5."));
        });
        editor=new KeyboardEntry(message,manual,()->live() && !reviewing && jpeg!=null);
        goal=entry(t("想让 DeepSeek 做什么？","What should DeepSeek do?"),300);
        ask=btn(this,t("让 DeepSeek 协助 · 预览一帧","DeepSeek · Preview one frame"),this::freeze);
        review=note(15,ink);
        upload=btn(this,t("同意发送此帧和任务","Send this frame and goal"),this::suggest);
        run=btn(this,t("确认执行这一步","Confirm this one action"),this::accept);
        discard=btn(this,t("取消 · 回到手动","Cancel · Back to manual"),this::resume);
        render();
        later(220);
    }
    private boolean live() { return !closed && owner.live(session); }
    private void updateHint() {
        hint.setText(pointerMode
            ? t("在画面上滑动定位，按「左键」点击。滚动作用在指针处。","Slide to aim, then press Left click. Scroll at the pointer.")
            : t("先点画面里的输入框，再按「键盘直输」。选词即写入，勿填密码。","Tap a PC field, then Live typing. No passwords."));
    }
    private void toggleMouse() {
        if (reviewing || jpeg==null) return;
        pointerMode=!pointerMode;
        image.cancelTouch();
        pointer.reset();
        mouse.setText(pointerMode?t("切回点按","Direct tap"):t("虚拟鼠标","Mouse"));
        mouse.setSelected(pointerMode);
        updateHint();
        image.invalidate();
        render();
    }
    private void atPointer(String kind) {
        gesture("manual",kind,pointerMode?pointer.x():500,pointerMode?pointer.y():500,"");
    }
    private void backspace(){
        if (!live() || reviewing || jpeg==null) return;
        if (typing && direct.composing()) {notifyUser(t("请先编辑当前拼音","Finish composing first."));return;}
        if (typing && burst.erase()){
            if (!burst.active()){removeCallbacks(flush); if(!pending) later(400);}
            direct.setHint(t("已删除待发字符","Unsent character deleted"));
            return;
        }
        if (!session.extendedInput()){notifyUser(t("退格需要电脑端 0.2.5","Backspace requires PC 0.2.5."));return;}
        if (pending){notifyUser(t("画面更新中，请稍后重试","Updating. Try again."));return;}
        gesture("manual","backspace",0,0,"");
    }
    private void openKeyboard() {
        if (typing) { closeKeyboard(); return; }
        if (!live() || reviewing || jpeg==null || (pending && !pendingPull)) {
            notifyUser(t("请待画面就绪后再试","Wait for the preview.")); return;
        }
        editor.dismiss();
        typing=true;
        direct.arm();
        render();
        if (!directEditor.open()) {
            closeKeyboard(); notifyUser(t("键盘未就绪，请重试","Keyboard not ready. Try again."));
        } else {
            postDelayed(this::revealPreview,380);
        }
    }
    private void revealPreview(){
        if (typing && live()) requestRectangleOnScreen(new Rect(0,image.getTop(),getWidth(),direct.getBottom()),true);
    }
    void keyboardInsets(boolean shown){
        if (!typing) return;
        if (shown && !imeWasShown) {imeWasShown=true; post(this::revealPreview);}
        else if (!shown && imeWasShown) post(()->{
            WindowInsets insets=getRootWindowInsets();
            if (typing && imeWasShown && Build.VERSION.SDK_INT>=30 && insets!=null &&
                    !insets.isVisible(WindowInsets.Type.ime())) closeKeyboard();
        });
    }
    private void notifyUser(String note) {
        submittedAt=Protocol.now(); status.setText(note);
        if (typing) direct.setHint(note);
    }
    private void closeKeyboard(){
        if (!typing) return;
        typing=imeWasShown=false;
        boolean unsent=burst.active();
        removeCallbacks(flush); burst.clear();
        direct.disarm(); directEditor.dismiss();
        if (!closed) {
            render();
            if (unsent) notifyUser(t("最后一段尚未提交，已取消","Last unsent text was cancelled."));
            if (!pending && !reviewing && live()) later(300);
        }
    }
    private void rejectTyping(){
        removeCallbacks(flush); burst.clear();
        notifyUser(t("未写入，请核对画面再输入","Not sent. Check the PC field."));
        if (!pending && live() && !reviewing) later(300);
    }
    private boolean commitTyping(String value){
        if (!typing || !live() || reviewing || jpeg==null || !direct.hasFocus()) return false;
        long now=Protocol.now();
        if (pending && !pendingPull || !ManualInput.accepts(value,session.extendedInput()) || !burst.append(picture,value,now)) {
            rejectTyping(); return true;
        }
        ticker.removeCallbacksAndMessages(null);
        removeCallbacks(flush);
        postDelayed(flush,burst.delay(now));
        direct.setHint(t("直输中 · 正在准备写入","Live · preparing text"));
        return true;
    }
    private void flushTyping(){
        if(!burst.active()) return;
        if (!typing || !live() || !direct.hasFocus() || reviewing || pending || jpeg==null) {
            rejectTyping();return;
        }
        String text=burst.take(picture,Protocol.now());
        if(text.isEmpty() || !session.request(picture,"manual","text",0,0,text)){
            rejectTyping();return;
        }
        pending=sendingDirect=true;
        direct.setHint(t("正在写入电脑…","Writing to PC…"));
    }
    private void later(long delay) {
        ticker.removeCallbacksAndMessages(null);
        ticker.postDelayed(()->{
            if (!live() || reviewing || pending || burst.active()) return;
            if (session.request("","manual","refresh",0,0,"")) pending=pendingPull=true;
            else later(250);
        },delay);
    }
    void show(String frame,String result,byte[] bytes,int width,int height) {
        if (!live() || reviewing) return;
        pending=pendingPull=false;
        boolean sent= sendingDirect;
        sendingDirect=false;
        picture=frame; jpeg=bytes;
        Bitmap prior=image.bitmap;
        image.bitmap=bytes==null?null:BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        if (burst.active() && !burst.matches(frame)) rejectTyping();
        if (typing && sent) {
            direct.setHint("submitted".equals(result)
                ? t("已提交 · 继续输入，勿填密码","Submitted · keep typing")
                : t("未确认 · 请核对后再输入","Check the PC field and try again."));
        }
        if (sendingDraft!=null) {
            if ("submitted".equals(result) && sendingDraft.contentEquals(message.getText())) message.setText("");
            sendingDraft=null;
        }
        if (image.bitmap==null) {
            picture=""; jpeg=null; image.cancelTouch(); pointer.reset(); editor.dismiss(); closeKeyboard();
        } else {
            if (prior!=null && (prior.getWidth()!=width || prior.getHeight()!=height)) {
                image.cancelTouch(); pointer.reset();
            }
            int h=Math.max(dp(130),Math.min(dp(360),(getWidth()>0?getWidth():dp(320))*height/width));
            if (image.getLayoutParams().height!=h) { image.getLayoutParams().height=h; image.requestLayout(); }
        }
        image.invalidate();
        if (!result.equals("live")) {
            submittedAt=Protocol.now();
            String s;
            switch (result) {
                case "stale": s=t("画面已变化，未执行。请重新操作。","Window changed. Try again."); break;
                case "paused": s=t("共享暂停 · 请在电脑上切回所选窗口","Paused · Bring the selected window to the front"); break;
                case "submitted": s=t("动作已发出，请核对窗口结果","Sent · Check the window for the result"); break;
                default: s=t("窗口未接受操作，请检查焦点与内容","Not confirmed · Check focus and content");
            }
            status.setText(s);
        } else if (Protocol.now()-submittedAt>1800 || status.getText().toString().startsWith(t("共享暂停","Paused")))
            status.setText(t("● 正在共享所选窗口","● Sharing one window"));
        render(); if (!burst.active()) later(jpeg==null?850:500);
    }
    private void gesture(String source,String kind,int x,int y,String text) {
        if (typing && !kind.equals("text")) {
            if (burst.active() || direct.composing()) {notifyUser(t("请先完成当前输入","Finish typing first.")); return;}
        }
        if (!live() || jpeg==null || pending || reviewing) {
            if (live() && !reviewing) status.setText(t("画面更新中，请再点一次","Updating · tap again"));
            return;
        }
        ticker.removeCallbacksAndMessages(null);
        if (!session.request(picture,source,kind,x,y,text)) { later(240); return; }
        if (kind.equals("text") && source.equals("manual")) sendingDraft=text;
        pending=true;
        status.setText(t("正在核验当前画面…","Checking the current frame…"));
        render();
    }
    private void freeze() {
        if (session.mode!=2 || reviewing || !live() || jpeg==null) return;
        if (pending) { status.setText(t("画面更新中，请再点一次","Updating · tap again")); return; }
        if (goal.getText().toString().trim().isEmpty()) { goal.setError(t("请填写任务","Enter a goal")); return; }
        ticker.removeCallbacksAndMessages(null);
        reviewing=true; revision++; image.cancelTouch(); image.invalidate(); editor.dismiss(); closeKeyboard();
        status.setText(t("画面已暂停 · 请检查隐私信息","Frozen · Check for private information"));
        review.setText(t("仅把上方这一帧和任务发送至 DeepSeek 官方 API，可能产生费用。请勿发送敏感信息。返回的动作需要再次确认。",
            "Only the still above and your goal will be sent to DeepSeek. API charges may apply. Check for sensitive content. Actions need separate approval."));
        render();
        upload.setVisibility(VISIBLE);
        image.requestRectangleOnScreen(new Rect(0,0,image.getWidth(),image.getHeight()));
    }
    private void suggest() {
        if (!reviewing || session.mode!=2 || jpeg==null || upload.getVisibility()!=VISIBLE) return;
        upload.setVisibility(GONE);
        int seq=++revision;
        Bundle payload=new Bundle();
        payload.putString("goal",goal.getText().toString().trim());
        payload.putByteArray("still",jpeg);
        review.setText(t("DeepSeek 正在分析本帧…","Analyzing this frame…"));
        CompletableFuture.supplyAsync(()->{
            if (closed || seq!=revision) return (Bundle)null;
            return owner.getContentResolver().call(Uri.parse("content://io.github.lazy.dsh.connectpreview.assist"),"suggest-v2",null,payload);
        }).whenComplete((reply,failure)->owner.runOnUiThread(()->{
            if (!live() || !reviewing || seq!=revision) return;
            String state=reply==null?"":reply.getString("status","");
            if ("no_key".equals(state)) {
                review.setText(t("请断开后在 DSH 体验版中配置 DeepSeek 官方密钥。","Set a DeepSeek API key in DSH Link Preview first.")); return;
            }
            if (!"ok".equals(state)) {
                review.setText(t("分析未完成，没有执行动作。","No suggestion. Nothing was executed.")+" "+state); return;
            }
            try {
                proposal=Suggestion.parse(reply.getString("proposal"));
                String label;
                switch(proposal.kind) {
                    case "none": label=t("无需操作","No action"); break;
                    case "text": label=t("输入文字","Type text")+"「"+proposal.text+"」"; break;
                    default:
                        label=(proposal.kind.equals("click")?t("点击","Click"):proposal.kind.equals("up")?t("上滚","Scroll up"):t("下滚","Scroll down"))
                            +"  ("+proposal.x+"/1000, "+proposal.y+"/1000)";
                        image.invalidate();
                }
                review.setText(t("实际动作  ·  ","Action  ·  ")+label+"\n"+t("模型说明  ·  ","Model note  ·  ")+proposal.note);
                run.setVisibility(proposal.kind.equals("none")?GONE:VISIBLE);
                if (!proposal.kind.equals("none")) run.setText(t("确认执行  ·  ","Approve  ·  ")+label);
            } catch (Exception bad) {
                proposal=null;
                review.setText(t("模型建议格式异常，已拒绝。","Invalid proposal rejected."));
            }
        }));
    }
    private void accept() {
        Suggestion approved=proposal;
        if (!reviewing || approved==null || approved.kind.equals("none") || session.mode!=2) return;
        revision++; reviewing=false; proposal=null; image.invalidate();
        render();
        gesture("assistant",approved.kind,approved.x,approved.y,approved.text);
    }
    private void resume() {
        revision++; reviewing=false; proposal=null; picture=""; jpeg=null;
        image.bitmap=null; image.invalidate(); render(); later(220);
    }
    private void render() {
        boolean manualMode=!reviewing;
        for (View v:new View[]{up,down,mouse,keyboard}) {
            v.setVisibility(manualMode?VISIBLE:GONE);
            v.setEnabled(jpeg!=null);
        }
        for (View v:new View[]{manual,message,hint}) {
            v.setVisibility(manualMode && !typing?VISIBLE:GONE);
            v.setEnabled(jpeg!=null);
        }
        direct.setVisibility(typing?VISIBLE:GONE);
        erase.setVisibility(manualMode && session.extendedInput()?VISIBLE:GONE);
        erase.setEnabled(jpeg!=null);
        keyboard.setText(typing?t("收起键盘","Close keyboard"):t("键盘直输","Live typing"));
        left.setVisibility(manualMode && pointerMode?VISIBLE:GONE);
        left.setEnabled(jpeg!=null);
        manual.setEnabled(jpeg!=null && sendingDraft==null);
        goal.setVisibility(session.mode==2 && !typing?VISIBLE:GONE);
        goal.setEnabled(manualMode);
        ask.setVisibility(session.mode==2 && manualMode && !typing?VISIBLE:GONE);
        ask.setEnabled(jpeg!=null);
        review.setVisibility(reviewing?VISIBLE:GONE);
        discard.setVisibility(reviewing?VISIBLE:GONE);
        if (!reviewing) { run.setVisibility(GONE); upload.setVisibility(GONE); review.setText(""); }
    }
    void stop() {
        closed=true; revision++;
        closeKeyboard();
        ticker.removeCallbacksAndMessages(null);
        image.cancelTouch(); pointer.reset(); editor.dismiss(); sendingDraft=null;
        image.bitmap=null; jpeg=null; proposal=null;
        goal.setText(""); message.setText("");
        removeAllViews();
    }

    private final class Preview extends View {
        private Bitmap bitmap;
        private final RectF area=new RectF();
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        private final Path arrow=new Path();
        private float px,py;
        private String onDown;
        Preview() {super(owner); setBackgroundColor(0xff161e2f); setFilterTouchesWhenObscured(true);}
        void cancelTouch() {
            onDown=null;
            pointer.cancel();
            if (getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        private void drawPointer(Canvas c) {
            float x=area.left+pointer.x()*area.width()/1000f;
            float y=area.top+pointer.y()*area.height()/1000f;
            int saved=c.save();
            c.clipRect(area); c.translate(x,y);
            if (area.right-x<dp(20)) c.scale(-1,1);
            if (area.bottom-y<dp(26)) c.scale(1,-1);
            arrow.rewind(); arrow.moveTo(0,0); arrow.lineTo(dp(2),dp(19));
            arrow.lineTo(dp(6),dp(15)); arrow.lineTo(dp(10),dp(23));
            arrow.lineTo(dp(14),dp(21)); arrow.lineTo(dp(10),dp(13));
            arrow.lineTo(dp(17),dp(13)); arrow.close();
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(3)); paint.setColor(Color.WHITE);
            c.drawPath(arrow,paint);
            paint.setStyle(Paint.Style.FILL); paint.setColor(0xff142245); c.drawPath(arrow,paint);
            c.restoreToCount(saved);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap==null) return;
            float scale=Math.min((float)getWidth()/bitmap.getWidth(),(float)getHeight()/bitmap.getHeight());
            float x=(getWidth()-scale*bitmap.getWidth())/2, y=(getHeight()-scale*bitmap.getHeight())/2;
            area.set(x,y,getWidth()-x,getHeight()-y);
            paint.setStyle(Paint.Style.FILL); paint.setColor(Color.WHITE);
            canvas.drawBitmap(bitmap,null,area,paint);
            if (pointerMode && !reviewing) drawPointer(canvas);
            if (proposal!=null && !proposal.kind.equals("text") && !proposal.kind.equals("none")) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(3)); paint.setColor(0xffee3544);
                canvas.drawCircle(area.left+proposal.x*area.width()/1000,area.top+proposal.y*area.height()/1000,dp(10),paint);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int action=e.getActionMasked();
            if (reviewing || bitmap==null || !live() || e.getPointerCount()!=1 ||
                    action==MotionEvent.ACTION_CANCEL || !area.contains(e.getX(),e.getY())) {
                cancelTouch(); return false;
            }
            if (pointerMode) {
                if (action==MotionEvent.ACTION_DOWN) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    pointer.begin(e.getX(),e.getY());
                } else if (action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP) {
                    if (pointer.move(e.getX(),e.getY(),area.width(),area.height(),e.getEventTime(),getResources().getDisplayMetrics().density)) invalidate();
                    if (action==MotionEvent.ACTION_UP) cancelTouch();
                }
                return true;
            }
            if (e.getActionMasked()==MotionEvent.ACTION_DOWN) {px=e.getX();py=e.getY();onDown=picture;return true;}
            if (e.getActionMasked()==MotionEvent.ACTION_UP && picture.equals(onDown) && Math.hypot(e.getX()-px,e.getY()-py)<dp(9)) {
                gesture("manual","click",Math.round((px-area.left)*1000/area.width()),Math.round((py-area.top)*1000/area.height()),"");
                onDown=null;
            }
            if(e.getActionMasked()==MotionEvent.ACTION_CANCEL) onDown=null;
            return true;
        }
    }
}
