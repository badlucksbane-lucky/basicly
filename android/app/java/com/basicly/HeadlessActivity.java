package com.basicly;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * The headless entrypoint: `adb shell am start -n com.basicly/.HeadlessActivity --es prompt ... [extras]`.
 *
 * MainActivity is the exported launcher activity, so any installed app can start it; it honours the
 * headless/test extras only from its own uid (Headless.extrasAllowed on the platform's caller uid). The
 * platform does not report the shell's uid to MainActivity (getLaunchedFromUid / ComponentCaller.getUid are
 * -1 unless the sender opts in with ActivityOptions.setShareIdentityEnabled, which `am start` cannot do), so
 * the shell comes in here instead. This activity is guarded in the manifest by android.permission.DUMP:
 * the shell holds it, and an ordinary app cannot get it (signature|privileged|development: only a system
 * app, or `pm grant` run from adb). It forwards the intent's extras to MainActivity from this app's own uid
 * and finishes; it has no UI.
 */
public class HeadlessActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent in = getIntent();
        if (saved == null && (in.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            Intent fwd = new Intent(this, MainActivity.class);
            Bundle extras = in.getExtras();
            if (extras != null) fwd.putExtras(extras);
            // one MainActivity: an existing instance gets onNewIntent, as a direct `am start` used to
            fwd.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            Log.i(Engine.TAG, "headless entry: forwarding " + (extras == null ? "[]" : extras.keySet()) + " to MainActivity");
            startActivity(fwd);
        }
        finish();
    }
}
