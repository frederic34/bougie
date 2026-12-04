package fr.frederic.bougie;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.zip.CRC32;

/**
 * Synchronisation des bougies proches par BLE, sans appairage ni connexion.
 *
 * Chaque téléphone diffuse en continu l'état courant de son groupe et écoute
 * les autres. Un état est identifié par (seq, owner) : le plus grand gagne.
 * Quand un téléphone reçoit un état plus récent, il l'adopte et le rediffuse,
 * ce qui le propage de proche en proche et l'apprend aux nouveaux venus.
 *
 * Données constructeur (identifiant 0xFFFF, réservé aux essais), 16 octets :
 *   [0..1]  'B' 'G'        signature
 *   [2]     version (1)
 *   [3..6]  CRC32 du code de groupe
 *   [7..10] seq            (uint32)
 *   [11..12] owner         auteur de l'état
 *   [13]    état           1 = allumée, 0 = éteinte
 *   [14..15] from          téléphone qui diffuse (compteur de voisins)
 */
@SuppressLint("MissingPermission")
public class BleSync {

    public interface Listener {
        void onRemoteState(boolean lit);
        void onStatus(String message, int peers);
    }

    public static final String DEFAULT_GROUP = "BOUGIE";
    private static final int COMPANY_ID = 0xFFFF;
    private static final int LEN = 16;
    private static final long PEER_TIMEOUT_MS = 6000;

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int me = new Random().nextInt(0x10000);
    private final Map<Integer, Long> peers = new HashMap<>();

    private String group = DEFAULT_GROUP;
    private int groupHash = hash(DEFAULT_GROUP);
    private boolean lit = true;
    private long seq = 0;
    private int owner;

    private BluetoothLeScanner scanner;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advCb;
    private boolean running, scanning;
    private String status = "";

    public BleSync(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
        this.owner = me;
    }

    public static String normalize(String g) {
        if (g == null) return DEFAULT_GROUP;
        String s = g.trim().toUpperCase(Locale.ROOT);
        if (s.length() > 20) s = s.substring(0, 20);
        return s.isEmpty() ? DEFAULT_GROUP : s;
    }

    private static int hash(String g) {
        CRC32 c = new CRC32();
        c.update(g.getBytes(StandardCharsets.UTF_8));
        return (int) c.getValue();
    }

    public boolean isLit() { return lit; }

    public String getGroup() { return group; }

    public void setGroup(String g) {
        group = normalize(g);
        groupHash = hash(group);
        seq = 0;
        owner = me;
        if (running) restart();
    }

    /** L'utilisateur a touché sa bougie. */
    public void setLocal(boolean on) {
        lit = on;
        seq = (seq + 1) & 0xFFFFFFFFL;
        owner = me;
        if (running) advertise();
    }

    public void start() {
        running = true;
        restart();
    }

    public void stop() {
        running = false;
        main.removeCallbacks(tick);
        stopAll();
    }

    /** Message à afficher, ou chaîne vide si tout va bien. */
    public void report(String message) {
        status = message;
        listener.onStatus(status, peers.size());
    }

    private void restart() {
        stopAll();
        status = "";
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null) { report("Pas de Bluetooth sur ce téléphone"); return; }
        if (!a.isEnabled()) { report("Bluetooth désactivé"); return; }
        try {
            scanner = a.getBluetoothLeScanner();
            advertiser = a.isMultipleAdvertisementSupported() ? a.getBluetoothLeAdvertiser() : null;
            if (scanner == null) { report("Bluetooth indisponible"); return; }
            scan();
            if (advertiser == null) status = "Réception seule (diffusion non prise en charge)";
            else advertise();
        } catch (SecurityException e) {
            report("Autorisation Bluetooth refusée");
            return;
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    private void stopAll() {
        try { if (scanning && scanner != null) scanner.stopScan(scanCb); } catch (Exception ignored) { }
        scanning = false;
        try { if (advCb != null && advertiser != null) advertiser.stopAdvertising(advCb); } catch (Exception ignored) { }
        advCb = null;
        peers.clear();
    }

    private byte[] prefix() {
        return new byte[] { 'B', 'G', 1,
                (byte) (groupHash >>> 24), (byte) (groupHash >>> 16), (byte) (groupHash >>> 8), (byte) groupHash };
    }

    private void scan() {
        byte[] p = prefix();
        byte[] mask = new byte[p.length];
        java.util.Arrays.fill(mask, (byte) 0xFF);
        ScanFilter f = new ScanFilter.Builder().setManufacturerData(COMPANY_ID, p, mask).build();
        ScanSettings s = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanner.startScan(Collections.singletonList(f), s, scanCb);
        scanning = true;
    }

    private void advertise() {
        if (advertiser == null) return;
        try {
            if (advCb != null) advertiser.stopAdvertising(advCb);
            byte[] d = new byte[LEN];
            System.arraycopy(prefix(), 0, d, 0, 7);
            d[7] = (byte) (seq >>> 24); d[8] = (byte) (seq >>> 16); d[9] = (byte) (seq >>> 8); d[10] = (byte) seq;
            d[11] = (byte) (owner >>> 8); d[12] = (byte) owner;
            d[13] = (byte) (lit ? 1 : 0);
            d[14] = (byte) (me >>> 8); d[15] = (byte) me;

            AdvertiseSettings set = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(false)
                    .setTimeout(0)
                    .build();
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(COMPANY_ID, d)
                    .build();
            advCb = new AdvertiseCallback() {
                @Override public void onStartFailure(int errorCode) {
                    if (errorCode != ADVERTISE_FAILED_ALREADY_STARTED)
                        report("Diffusion BLE impossible (" + errorCode + ") : réception seule");
                }
            };
            advertiser.startAdvertising(set, data, advCb);
        } catch (SecurityException e) {
            report("Autorisation Bluetooth refusée");
        }
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult r) {
            main.post(() -> handle(r));
        }
        @Override public void onBatchScanResults(List<ScanResult> results) {
            for (ScanResult r : results) main.post(() -> handle(r));
        }
        @Override public void onScanFailed(int errorCode) {
            main.post(() -> report("Écoute BLE impossible (" + errorCode + ")"));
        }
    };

    private void handle(ScanResult r) {
        if (!running) return;
        ScanRecord rec = r.getScanRecord();
        if (rec == null) return;
        byte[] d = rec.getManufacturerSpecificData(COMPANY_ID);
        if (d == null || d.length < LEN) return;
        byte[] p = prefix();
        for (int i = 0; i < p.length; i++) if (d[i] != p[i]) return;

        int from = ((d[14] & 0xFF) << 8) | (d[15] & 0xFF);
        if (from == me) return;
        peers.put(from, SystemClock.elapsedRealtime());

        long s = ((long) (d[7] & 0xFF) << 24) | ((d[8] & 0xFF) << 16) | ((d[9] & 0xFF) << 8) | (d[10] & 0xFF);
        int o = ((d[11] & 0xFF) << 8) | (d[12] & 0xFF);
        boolean st = d[13] != 0;

        if (s > seq || (s == seq && o > owner)) {
            seq = s;
            owner = o;
            boolean changed = st != lit;
            lit = st;
            advertise();
            if (changed) listener.onRemoteState(lit);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            Iterator<Map.Entry<Integer, Long>> it = peers.entrySet().iterator();
            while (it.hasNext()) if (now - it.next().getValue() > PEER_TIMEOUT_MS) it.remove();
            listener.onStatus(status, peers.size());
            if (running) main.postDelayed(this, 1000);
        }
    };
}
