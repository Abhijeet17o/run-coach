package com.abhijeet17o.runcoach;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

/** Bridge between the web page and the background timer service. */
@CapacitorPlugin(
    name = "Coach",
    permissions = {@Permission(strings = {"android.permission.POST_NOTIFICATIONS"}, alias = "notify")}
)
public class CoachPlugin extends Plugin {
    private static String link = "";
    private static boolean asked = false;

    @Override
    public void load() {
        grab(getActivity().getIntent());
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        grab(intent);
    }

    /** Remembers a runcoach:// sign-in link until the page asks for it. */
    private void grab(Intent i) {
        if (i == null) return;
        Uri u = i.getData();
        if (u != null && "runcoach".equals(u.getScheme())) {
            link = u.toString();
            i.setData(null);
        }
    }

    /** Sends the whole session (timeline, sound, paused or not) to the service. */
    @PluginMethod
    public void set(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && !asked && getPermissionState("notify") != PermissionState.GRANTED) {
            asked = true;
            requestPermissionForAlias("notify", call, "permDone");
            return;
        }
        send(call);
    }

    @PermissionCallback
    private void permDone(PluginCall call) {
        send(call);
    }

    private void send(PluginCall call) {
        try {
            Intent i = new Intent(getContext(), CoachService.class)
                .setAction(CoachService.A_SET)
                .putExtra("cfg", call.getData().toString());
            ContextCompat.startForegroundService(getContext(), i);
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getContext().stopService(new Intent(getContext(), CoachService.class));
        getContext().getSystemService(android.app.NotificationManager.class).cancel(2);
        call.resolve();
    }

    /** Plays one cue right now (for the test button). */
    @PluginMethod
    public void play(PluginCall call) {
        try {
            Intent i = new Intent(getContext(), CoachService.class)
                .setAction(CoachService.A_PLAY)
                .putExtra("kind", call.getString("kind", "tick"));
            getContext().startService(i);
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void state(PluginCall call) {
        JSObject o = new JSObject();
        o.put("active", CoachService.active);
        o.put("paused", CoachService.paused);
        o.put("ended", CoachService.ended);
        o.put("stopped", CoachService.stopped);
        o.put("at", CoachService.active ? CoachService.elapsed() : CoachService.finalAt);
        call.resolve(o);
    }

    /** Clears the "ended" and "stopped" flags once the page has seen them. */
    @PluginMethod
    public void ack(PluginCall call) {
        CoachService.ended = false;
        CoachService.stopped = false;
        call.resolve();
    }

    @PluginMethod
    public void openUrl(PluginCall call) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(call.getString("url", "")));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void takeLink(PluginCall call) {
        JSObject o = new JSObject();
        o.put("url", link);
        link = "";
        call.resolve(o);
    }
}
