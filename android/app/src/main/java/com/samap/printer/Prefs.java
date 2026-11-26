package com.samap.printer;

import android.content.Context;
import android.content.SharedPreferences;

/** Saved settings: website address, device key, last printer address, whether the service should run. */
final class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("samap", Context.MODE_PRIVATE); }

    String server() { return p.getString("server", ""); }
    String token() { return p.getString("token", ""); }
    String printer() { return p.getString("printer", ""); }
    boolean enabled() { return p.getBoolean("enabled", false); }

    void setServer(String s) { p.edit().putString("server", s.trim()).apply(); }
    void setToken(String s) { p.edit().putString("token", s.trim()).apply(); }
    void setPrinter(String s) { p.edit().putString("printer", s).apply(); }
    void setEnabled(boolean b) { p.edit().putBoolean("enabled", b).apply(); }

    boolean configured() { return server().startsWith("http") && !token().isEmpty(); }
}
