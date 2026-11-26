package com.samap.printer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** One simple screen: status, a big Start/Stop button, one-time setup buttons, and settings. */
public class MainActivity extends Activity {
    private static final int BRAND = 0xFF1F3A5F, BLUE = 0xFF2F6FB0, GREEN = 0xFF1F8A4C, RED = 0xFFC0392B,
            MUTED = 0xFF6A7484, BG = 0xFFF4F6F9;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private TextView main, printer, alert, log;
    private Button toggle, notifBtn, batteryBtn;
    private View alertBox;
    private EditText server, token;

    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 1000); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        setContentView(buildUi());
        if (prefs.enabled() && prefs.configured() && !Status.running) PrintService.start(this);
    }

    @Override protected void onResume() { super.onResume(); handler.post(tick); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(tick); }

    // ------------------------------------------------------------------ UI
    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(col);

        TextView title = text("Samap Printer", 26, BRAND, true);
        col.addView(title);
        col.addView(text("Keep this phone's hotspot ON and the printer switched ON.", 15, MUTED, false));

        // Status card
        LinearLayout card = card();
        main = text("", 21, Color.BLACK, true);
        printer = text("", 16, MUTED, false);
        card.addView(main);
        card.addView(printer);
        col.addView(card);

        // Alert box (jam, no paper...)
        LinearLayout ab = card();
        ab.setBackground(round(0xFFFDECEA, 14));
        alert = text("", 19, RED, true);
        ab.addView(alert);
        alertBox = ab;
        col.addView(ab);

        toggle = new Button(this);
        toggle.setTextSize(20);
        toggle.setTextColor(Color.WHITE);
        toggle.setAllCaps(false);
        toggle.setTypeface(Typeface.DEFAULT_BOLD);
        toggle.setMinHeight(dp(64));
        toggle.setOnClickListener(v -> onToggle());
        col.addView(toggle, lp(dp(8)));

        // One-time setup
        col.addView(header("One-time setup"));
        notifBtn = button("1. Allow notifications (for jam alerts)", v -> askNotifications());
        col.addView(notifBtn);
        batteryBtn = button("2. Let the app run in the background", v -> askBattery());
        col.addView(batteryBtn);
        col.addView(button("3. Open hotspot settings (2.4 GHz, auto-off OFF)", v -> openHotspot()));
        col.addView(button("4. App settings (allow Autostart on Xiaomi/Vivo/Oppo)", v -> openAppSettings()));

        // Connection settings (filled in once by A)
        col.addView(header("Connection (person A fills this once)"));
        server = edit("Website address, e.g. https://samap-print.yourname.workers.dev", false);
        server.setText(prefs.server());
        col.addView(server);
        token = edit("Device key", true);
        token.setText(prefs.token());
        col.addView(token);
        col.addView(button("Save", v -> save()));

        col.addView(header("Details"));
        log = text("", 12, MUTED, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        col.addView(log);
        return scroll;
    }

    private void refresh() {
        boolean on = Status.running;
        main.setText(on ? Status.main : (prefs.configured() ? "Stopped - press START" : "Not set up yet"));
        main.setTextColor(on ? (Status.main.startsWith("Ready") || Status.main.startsWith("Printed") ? GREEN : Color.BLACK) : RED);
        printer.setText(on ? Status.printer : "Printing from home will not work while stopped.");
        boolean hasAlert = on && !Status.alertTitle.isEmpty();
        alertBox.setVisibility(hasAlert ? View.VISIBLE : View.GONE);
        if (hasAlert) alert.setText("⚠ " + Status.alertTitle + "\n\n" + Status.alertText);
        toggle.setText(on ? "STOP" : "START");
        toggle.setBackground(round(on ? 0xFF8A94A6 : GREEN, 14));
        notifBtn.setText((notificationsAllowed() ? "✓ " : "") + "1. Allow notifications (for jam alerts)");
        batteryBtn.setText((batteryUnrestricted() ? "✓ " : "") + "2. Let the app run in the background");
        log.setText(Status.logText());
    }

    // ------------------------------------------------------------------ actions
    private void onToggle() {
        if (Status.running) {
            prefs.setEnabled(false);
            PrintService.stop(this);
        } else {
            if (!prefs.configured()) {
                Toast.makeText(this, "Enter the website address and device key first", Toast.LENGTH_LONG).show();
                return;
            }
            if (!notificationsAllowed()) askNotifications();
            prefs.setEnabled(true);
            PrintService.start(this);
        }
        handler.postDelayed(this::refresh, 300);
    }

    private void save() {
        String s = server.getText().toString().trim();
        if (!s.startsWith("http")) s = "https://" + s;
        prefs.setServer(s);
        prefs.setToken(token.getText().toString());
        server.setText(prefs.server());
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        if (Status.running) {                       // restart with the new settings
            PrintService.stop(this);
            handler.postDelayed(() -> PrintService.start(this), 800);
        }
    }

    private boolean notificationsAllowed() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed()) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    private boolean batteryUnrestricted() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    @SuppressWarnings("BatteryLife")
    private void askBattery() {
        if (!batteryUnrestricted()) {
            if (open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())))) return;
        }
        open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
    }

    private void openHotspot() {
        Intent tether = new Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings");
        if (!open(tether)) open(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
    }

    private void openAppSettings() {
        open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    private boolean open(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ view helpers
    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = top;
        return p;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s.toUpperCase(), 13, MUTED, true);
        t.setLayoutParams(lp(dp(22)));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(round(Color.WHITE, 14));
        c.setLayoutParams(lp(dp(14)));
        return c;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(BLUE);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setBackground(round(Color.WHITE, 12));
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setLayoutParams(lp(dp(8)));
        b.setOnClickListener(l);
        return b;
    }

    private EditText edit(String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setLayoutParams(lp(dp(8)));
        return e;
    }
}
