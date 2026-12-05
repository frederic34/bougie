package fr.frederic.bougie;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements BleSync.Listener {

    private static final int REQ_PERMS = 1;
    private static final int REQ_BT_ON = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private BleSync sync;
    private SharedPreferences prefs;
    private boolean pageReady, resumed, askedPerms, askedBtOn;

    private final BroadcastReceiver btState = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (resumed) startSync();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // La bougie reste allumée : l'écran ne se met pas en veille.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences("bougie", MODE_PRIVATE);
        sync = new BleSync(this, this);
        sync.setGroup(prefs.getString("group", BleSync.DEFAULT_GROUP));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#120c08"));
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);

        web.addJavascriptInterface(new Bridge(), "AndroidBougie");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                pageReady = true;
                js("bougie.remote(" + sync.isLit() + ")");
            }
        });

        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(btState, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(btState, f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        web.onResume();
        startSync();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        sync.stop();
        web.onPause();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(btState); } catch (Exception ignored) { }
        web.destroy();
        super.onDestroy();
    }

    private String[] neededPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[] {
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT };
        }
        return new String[] { Manifest.permission.ACCESS_FINE_LOCATION };
    }

    /** Vérifie autorisations et Bluetooth, puis lance la synchro. */
    @SuppressLint("MissingPermission")
    private void startSync() {
        List<String> missing = new ArrayList<>();
        for (String p : neededPermissions())
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);

        if (!missing.isEmpty()) {
            if (!askedPerms) {
                askedPerms = true;
                requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            } else {
                sync.report("Synchro coupée : autorisation « Appareils à proximité » refusée");
            }
            return;
        }

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a != null && !a.isEnabled() && !askedBtOn) {
            askedBtOn = true;
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON);
                return;
            } catch (Exception ignored) { }
        }

        sync.start();

        // Avant Android 12, le scan BLE ne remonte rien si la localisation est coupée.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm != null && !lm.isLocationEnabled())
                sync.report("Active la localisation pour voir les autres bougies");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // onResume() relance startSync() après la fermeture de la boîte de dialogue.
    }

    // ---- BleSync.Listener ----

    @Override public void onRemoteState(boolean lit) {
        js("bougie.remote(" + lit + ")");
    }

    @Override public void onStatus(String message, int peers) {
        js("bougie.status(" + JSONObject.quote(message) + "," + peers + ","
                + JSONObject.quote(sync.getGroup()) + ")");
    }

    private void js(String code) {
        if (!pageReady) return;
        main.post(() -> web.evaluateJavascript("window.bougie&&" + code, null));
    }

    // ---- Pont page <-> Android ----

    private class Bridge {
        @JavascriptInterface public void toggled(boolean lit) {
            main.post(() -> sync.setLocal(lit));
        }

        @JavascriptInterface public String group() {
            return sync.getGroup();
        }

        @JavascriptInterface public void setGroup(String g) {
            main.post(() -> {
                String n = BleSync.normalize(g);
                prefs.edit().putString("group", n).apply();
                sync.setGroup(n);
                onStatus("", 0);
            });
        }
    }

    // ---- Plein écran ----

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }
}
