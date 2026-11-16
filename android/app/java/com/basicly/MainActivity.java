package com.basicly;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.QuoteSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * basicly's screen: status line, the transcript (each channel styled on its own: S as speech, T as
 * monospace text, tool calls, graphics notices, declines), question box + Send. Plain android.widget
 * views built in code. Every question runs on Engine's executor, never this thread; lines appear as
 * the pipeline routes them.
 *
 * Headless: `am start -n com.basicly/.HeadlessActivity --es prompt "<question>" [--ez no_grammar true]
 * [--ez open true] [--ez yes true] [--ei max_tokens N] [--ei n_ctx N] [--ez new_conversation true]` runs the
 * full pipeline (new_conversation first forgets the history; it also works without a prompt); Engine logs it
 * under tag `basicly` and writes files/last-run.json. The "New conversation" button does the same reset.
 *
 * M3: Stop (= --ez cancel true), Mute (= --ez mute true per run), the mic button (SpeechRecognizer, = --ez voice
 * true; --es voice_test EVENT drives its handlers), and the confirm dialog for changing tools asked from the UI.
 */
public class MainActivity extends Activity implements Engine.Listener {
    private static final int REQ_MIC = 1;
    private static final int SPEECH = Color.rgb(0x1a, 0x4f, 0x9c);
    private static final int TOOL = Color.rgb(0x8a, 0x4b, 0x00);
    private static final int GRAPHICS = Color.rgb(0x2e, 0x6b, 0x2e);
    private static final int MUTED = Color.rgb(0x77, 0x77, 0x77);
    private static final int ERROR = Color.rgb(0xb0, 0x1c, 0x1c);
    private static final int TEXT_BG = Color.rgb(0xee, 0xee, 0xee);

    private Engine engine;
    private TextView status;
    private TextView output;
    private ScrollView scroll;
    private EditText input;
    private Button send;
    private Button reset;
    private Button stop;
    private Button mute;
    private Button mic;
    private Voice voice;
    private String voiceState = "idle";
    private AlertDialog dialog;

    /** The confirm dialog for tools that change something (Confirmation waits on the engine thread). */
    private final Confirmation.Asker asker = new Confirmation.Asker() {
        @Override public boolean show(String name, String json, Confirmation.Answer answer) {
            if (isFinishing() || isDestroyed()) return false;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) { answer.answer(false); return; }
                if (dialog != null) dialog.dismiss();
                dialog = new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Allow " + name + "?")
                        .setMessage("basicly wants to run this tool call, which changes something:\n\n" + json)
                        .setPositiveButton("Allow", (d, w) -> answer.answer(true))
                        .setNegativeButton("Deny", (d, w) -> answer.answer(false))
                        .setOnCancelListener(d -> answer.answer(false))        // back / tap outside
                        .setOnDismissListener(d -> answer.answer(false))       // any other close (first answer wins)
                        .create();
                dialog.show();
            });
            return true;
        }
        @Override public void dismiss() {
            runOnUiThread(() -> { if (dialog != null && dialog.isShowing()) dialog.dismiss(); dialog = null; });
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setShowWhenLocked(true);   // lets an adb-launched run show (and be screenshotted) over the keyguard
        setTurnScreenOn(true);
        buildUi();
        engine = Engine.get(this);
        engine.setListener(this);
        engine.setAsker(asker);
        voice = new Voice(this, new Voice.Callback() {
            @Override public void partial(String text) { input.setText(text); input.setSelection(text.length()); }
            @Override public void heard(String q) {
                input.setText("");
                engine.voiceEvent("ask", q);
                engine.ask(q, new Basicly.Settings(), false, "voice", !voiceHeadless, voiceMute, q);
                voiceHeadless = false;
                refresh();
            }
            @Override public void failed(String what, String message) { engine.noticeVoice(message); voiceHeadless = false; }
            @Override public void state(String st) { voiceState = st; refresh(); }
            @Override public void event(String kind, String detail) { engine.voiceEvent(kind, detail); }
        });
        Intent i = getIntent();
        boolean fromHistory = (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (!trusted(i, false) || !handle(i, saved != null, fromHistory)) engine.preloadIfIdle();
        refresh();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (trusted(intent, true)) handle(intent, false, false);
        refresh();
    }

    @Override
    protected void onDestroy() {
        engine.clearListener(this);
        engine.clearAsker(asker);
        if (dialog != null) dialog.dismiss();   // its dismiss listener answers Deny
        voice.destroy();
        super.onDestroy();
    }

    private boolean voiceHeadless;   // the current listen was started by the voice / voice_test extra
    private boolean voiceMute;       // ... with the mute extra

    private void onMic() {
        if ("listening".equals(voiceState)) { voice.stop(); return; }
        if (engine.busy()) return;
        voiceHeadless = false;
        voiceMute = false;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            engine.voiceEvent("permission_request", "RECORD_AUDIO");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        voice.start();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_MIC) return;
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        engine.voiceEvent("permission_result", granted ? "granted" : "denied");
        if (granted) voice.start();
        else voice.fail("denied", VoiceText.PERMISSION_DENIED);
    }

    /**
     * This activity is exported (the launcher), so the headless/test extras are honoured only when the
     * platform says the intent came from the shell or from this app (Headless.extrasAllowed). In practice the
     * platform reports only this app's own uid here (the shell's is -1, see HeadlessActivity), so adb goes
     * through HeadlessActivity, which forwards from this uid. Any other sender gets the app opened normally:
     * its extras are dropped here and a logcat note says so. An intent with no extras (the launcher icon,
     * Recents) is not checked at all.
     */
    private boolean trusted(Intent i, boolean newIntent) {
        Bundle extras = i.getExtras();
        if (extras == null || extras.isEmpty()) return true;
        int uid = callerUid(newIntent);
        if (Headless.extrasAllowed(uid, Process.myUid())) return true;
        Log.w(Engine.TAG, "launch from uid " + uid + " (not the shell or this app): ignoring its extras " + extras.keySet()
                + " (headless runs: am start -n com.basicly/.HeadlessActivity)");
        i.replaceExtras((Bundle) null);
        return false;
    }

    /**
     * The uid that sent this intent, as the platform reports it (-1 when it will not say). API 35+: the
     * intent's own ComponentCaller (getInitialCaller for the launch, getCurrentCaller in onNewIntent: a
     * singleTop activity gets later intents from other senders); called by reflection because the build's
     * android.jar is API 34. API 34: getLaunchedFromUid, which only describes the first launch, so a new
     * intent there is unknown (-1). Never getReferrer()/getCallingPackage(): the sender can spoof those or
     * they are null for startActivity.
     */
    private int callerUid(boolean newIntent) {
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                Object c = Activity.class.getMethod(newIntent ? "getCurrentCaller" : "getInitialCaller").invoke(this);
                int uid = (Integer) c.getClass().getMethod("getUid").invoke(c);
                Log.i(Engine.TAG, "caller uid " + uid + " (" + (newIntent ? "new intent" : "launch") + ", launchedFrom " + getLaunchedFromUid() + ")");
                return uid;
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(Engine.TAG, "caller uid unavailable: " + e);
                return -1;
            }
        }
        if (Build.VERSION.SDK_INT >= 34 && !newIntent) return getLaunchedFromUid();
        return -1;
    }

    /** Runs the intent's cancel, reset, voice and/or prompt; true when a prompt (or voice) was queued. */
    private boolean handle(Intent i, boolean restored, boolean fromHistory) {
        if (Headless.shouldRun(i.getBooleanExtra(Headless.EXTRA_CANCEL, false), restored, fromHistory)) {
            i.removeExtra(Headless.EXTRA_CANCEL);
            engine.cancel("headless");
        }
        String tts = i.getStringExtra(Headless.EXTRA_TTS_TEST);
        if (tts != null && !restored && !fromHistory) { i.removeExtra(Headless.EXTRA_TTS_TEST); engine.ttsTest(tts.trim()); }
        boolean muteRun = i.getBooleanExtra(Headless.EXTRA_MUTE, false);
        String hook = i.getStringExtra(Headless.EXTRA_VOICE_TEST);
        if (hook != null && !restored && !fromHistory) {
            i.removeExtra(Headless.EXTRA_VOICE_TEST);
            VoiceText.Hook h = VoiceText.parseHook(hook);
            if (h == null) engine.voiceEvent("test_hook", "malformed: " + hook);
            else { voiceHeadless = true; voiceMute = muteRun; voice.test(h); }
        }
        if (Headless.shouldRun(i.getBooleanExtra(Headless.EXTRA_VOICE, false), restored, fromHistory)) {
            i.removeExtra(Headless.EXTRA_VOICE);
            voiceHeadless = true;
            voiceMute = muteRun;
            voice.start();          // headless: no permission prompt; not granted is reported as denied
        }
        String model = i.getStringExtra(Headless.EXTRA_MODEL);
        if (model != null && !restored && !fromHistory) {
            i.removeExtra(Headless.EXTRA_MODEL);     // switch first: a prompt in the same intent runs on the new model
            engine.selectModel(model, "headless");
        }
        if (Headless.shouldRun(i.getBooleanExtra(Headless.EXTRA_NEW_CONVERSATION, false), restored, fromHistory)) {
            i.removeExtra(Headless.EXTRA_NEW_CONVERSATION);   // never reset twice for the same intent
            engine.newConversation("headless");
        }
        // M4 test extras: a diagram without the model, the raw native path, the fuzz run (queued like questions)
        if (!restored && !fromHistory) {
            String dot = i.getStringExtra(Headless.EXTRA_DOT);
            if (dot != null) { i.removeExtra(Headless.EXTRA_DOT); engine.renderDot(dot, "dot_extra"); }
            String dotFile = i.getStringExtra(Headless.EXTRA_DOT_FILE);
            if (dotFile != null) {
                i.removeExtra(Headless.EXTRA_DOT_FILE);
                String n = Headless.dotFileName(dotFile);
                if (n == null) Log.w(Engine.TAG, "dot_file refused (a plain file name in the files dir only): " + dotFile);
                else engine.renderDotFile(n);
            }
            String raw = i.getStringExtra(Headless.EXTRA_GV_RAW);
            if (raw != null) { i.removeExtra(Headless.EXTRA_GV_RAW); engine.gvRaw(raw); }
            int fuzz = Headless.fuzzCount(i.getIntExtra(Headless.EXTRA_GV_FUZZ, 0));
            if (fuzz > 0) {
                i.removeExtra(Headless.EXTRA_GV_FUZZ);
                engine.gvFuzz(fuzz, i.getLongExtra(Headless.EXTRA_GV_SEED, 1L));
            }
        }
        String prompt = Headless.promptFrom(i.getStringExtra(Headless.EXTRA_PROMPT));
        if (!Headless.shouldRun(prompt, restored, fromHistory)) return false;
        Basicly.Settings s = Headless.settings(
                i.getBooleanExtra(Headless.EXTRA_NO_GRAMMAR, false),
                i.getBooleanExtra(Headless.EXTRA_OPEN, false),
                i.getIntExtra(Headless.EXTRA_MAX_TOKENS, 0),
                i.getIntExtra(Headless.EXTRA_N_PREDICT, 0),
                i.getIntExtra(Headless.EXTRA_N_CTX, 0));
        s.toolGrammar = !i.getBooleanExtra(Headless.EXTRA_STATIC_GRAMMAR, false);
        s.toolFirst = !i.getBooleanExtra(Headless.EXTRA_NO_TOOL_FIRST, false);
        s.diagramFirst = !i.getBooleanExtra(Headless.EXTRA_NO_DIAGRAM_FIRST, false);
        boolean yes = i.getBooleanExtra(Headless.EXTRA_YES, false);
        i.removeExtra(Headless.EXTRA_PROMPT);   // never run the same intent twice
        Log.i(Engine.TAG, "headless question (grammar " + s.grammar + ", open " + s.open + ", yes " + yes
                + ", max_tokens " + s.maxTokens + ", n_ctx " + s.contextSize + ", tool grammar " + s.toolGrammar + ", mute " + muteRun + "): " + prompt);
        engine.ask(prompt, s, yes, "headless", false, muteRun, null);
        return true;
    }

    private void onSend() {
        String q = Headless.promptFrom(input.getText().toString());
        if (q == null || engine.busy()) return;
        input.setText("");
        engine.ask(q, new Basicly.Settings(), false, "ui", true, false, null);
        refresh();
    }

    private void onStopPressed() {
        engine.cancel("ui");
        if ("listening".equals(voiceState)) voice.stop();
        refresh();
    }

    private void onNewConversation() {
        if (engine.busy()) return;
        engine.newConversation("ui");
        refresh();
    }

    private void refresh() {
        String sys = engine.systemInfo();
        status.setText(engine.status() + ("listening".equals(voiceState) ? " | listening ..." : "") + (sys.isEmpty() ? "" : "\n" + sys.trim()));
        boolean busy = engine.busy();
        send.setEnabled(!busy);
        reset.setEnabled(!busy);
        stop.setEnabled(busy || "listening".equals(voiceState));
        mic.setEnabled(!busy);
        mic.setText("listening".equals(voiceState) ? "Listening" : "Mic");
        mute.setText(engine.muted() ? "Unmute" : "Mute");
        String sp = engine.speechState();
        if (!sp.equals("ok")) status.append("\nspeech: " + sp);
        output.setText(render(engine.transcript()));
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** The transcript as styled text: one paragraph per entry, styled by channel. */
    private CharSequence render(List<Engine.Entry> entries) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        for (Engine.Entry e : entries) {
            if ("question".equals(e.kind) && b.length() > 0) b.append('\n');
            int st = b.length();
            switch (e.kind) {
                case "question":
                    b.append("> ").append(e.text).append('\n');
                    span(b, st, new StyleSpan(Typeface.BOLD));
                    break;
                case "speech":
                    b.append(e.text).append('\n');
                    span(b, st, new QuoteSpan(SPEECH));
                    span(b, st, new ForegroundColorSpan(SPEECH));
                    span(b, st, new RelativeSizeSpan(1.1f));
                    break;
                case "text":
                    b.append(e.text).append('\n');
                    span(b, st, new TypefaceSpan("monospace"));
                    span(b, st, new BackgroundColorSpan(TEXT_BG));
                    span(b, st, new LeadingMarginSpan.Standard(dp(10)));
                    break;
                case "tool":
                    b.append(e.text).append('\n');
                    span(b, st, new TypefaceSpan("monospace"));
                    span(b, st, new ForegroundColorSpan(TOOL));
                    span(b, st, new RelativeSizeSpan(0.85f));
                    break;
                case "graphics": {
                    b.append(e.text).append('\n');
                    span(b, st, new TypefaceSpan("monospace"));
                    span(b, st, new ForegroundColorSpan(GRAPHICS));
                    span(b, st, new RelativeSizeSpan(0.85f));
                    Drawable img = picture(Graphviz.pngPath(e.text));     // M4: the diagram itself, inline
                    if (img != null) {
                        int at = b.length();
                        b.append("\uFFFC\n");
                        b.setSpan(new ImageSpan(img, ImageSpan.ALIGN_BOTTOM), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    break;
                }
                case "decline":
                    b.append(e.text).append('\n');
                    span(b, st, new QuoteSpan(MUTED));
                    span(b, st, new ForegroundColorSpan(MUTED));
                    span(b, st, new StyleSpan(Typeface.ITALIC));
                    break;
                case "error":
                    b.append("[error] ").append(e.text).append('\n');
                    span(b, st, new ForegroundColorSpan(ERROR));
                    break;
                default:      // notice
                    b.append(e.text).append('\n');
                    span(b, st, new ForegroundColorSpan(ERROR));
                    span(b, st, new StyleSpan(Typeface.ITALIC));
            }
        }
        return b;
    }

    /** Rendered diagrams by path (decoded once; the transcript is re-rendered on every change). */
    private final java.util.LinkedHashMap<String, Drawable> pictures = new java.util.LinkedHashMap<String, Drawable>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Drawable> e) { return size() > 24; }
    };

    /** The PNG at path as a drawable at 1 px = 1 dp (a 320x240 diagram is 320 dp wide), or null. */
    private Drawable picture(String path) {
        if (path == null) return null;
        Drawable d = pictures.get(path);
        if (d != null) return d;
        Bitmap bm = BitmapFactory.decodeFile(path);
        if (bm == null) return null;
        d = new BitmapDrawable(getResources(), bm);
        int w = dp(bm.getWidth()), h = dp(bm.getHeight());
        int max = getResources().getDisplayMetrics().widthPixels - dp(24);
        if (w > max) { h = h * max / w; w = max; }
        d.setBounds(0, 0, w, h);
        pictures.put(path, d);
        return d;
    }

    private static void span(SpannableStringBuilder b, int start, Object what) {
        b.setSpan(what, start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // Engine.Listener: called on the engine thread; hop to the UI thread.
    @Override public void onStatus() { runOnUiThread(this::refreshIfAlive); }
    @Override public void onText() { runOnUiThread(this::refreshIfAlive); }
    @Override public void onDone(RunReport r) { runOnUiThread(this::refreshIfAlive); }

    private void refreshIfAlive() { if (!isDestroyed()) refresh(); }

    private void buildUi() {
        int pad = dp(8);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setFitsSystemWindows(true);

        TextView title = new TextView(this);
        title.setText("basicly");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setTextColor(MUTED);
        status.setMaxLines(5);
        root.addView(status, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        reset = new Button(this);
        reset.setText("New conversation");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> onNewConversation());
        bar.addView(reset, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        stop = new Button(this);
        stop.setText("Stop");
        stop.setAllCaps(false);
        stop.setOnClickListener(v -> onStopPressed());
        bar.addView(stop, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        mute = new Button(this);
        mute.setText("Mute");
        mute.setAllCaps(false);
        mute.setOnClickListener(v -> { engine.setMuted(!engine.muted()); refresh(); });
        bar.addView(mute, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        output.setTextIsSelectable(true);
        output.setLineSpacing(dp(2), 1f);
        output.setPadding(0, pad, 0, pad);
        scroll.addView(output, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        input = new EditText(this);
        input.setHint("Ask basicly a question");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, actionId, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEND || enter) { onSend(); return true; }
            return false;
        });
        row.addView(input, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        mic = new Button(this);
        mic.setText("Mic");
        mic.setAllCaps(false);
        mic.setOnClickListener(v -> onMic());
        row.addView(mic, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        send = new Button(this);
        send.setText("Send");
        send.setOnClickListener(v -> onSend());
        row.addView(send, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        root.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
