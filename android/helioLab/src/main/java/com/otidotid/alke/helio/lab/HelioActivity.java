package com.otidotid.alke.helio.lab;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.text.SimpleDateFormat;

/** Foreground-only probe of the public standard BLE HR service. No storage or Zepp vendor commands. */
@SuppressWarnings("deprecation")
public final class HelioActivity extends Activity {
    private static final UUID HRS = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HRM = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int BG = 0xff101923, PANEL = 0xff1c2937, INK = 0xffeef6fb, MUTED = 0xff9ab0c1, CYAN = 0xff62e2ec;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> devices = new LinkedHashMap<>();
    private final Set<String> listed = new HashSet<>();
    private final StringBuilder history = new StringBuilder();
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private boolean scanning, ready;
    private long lastValid;
    private int samples;
    private TextView status, bpm, detail, logs;
    private LinearLayout results;
    private Button scan, disconnect;
    private final Runnable stopScanTimer = () -> { stopScanning(); if (gatt == null) status.setText(devices.isEmpty() ? "No compatible device found" : "Select your Helio Strap"); };
    private final Runnable connectTimer = () -> { if (gatt != null && !ready) fail("Connection / subscription timed out"); };
    private final Runnable staleTimer = new Runnable() {
        public void run() {
            if (ready && (lastValid == 0 || SystemClock.elapsedRealtime() - lastValid > 8000)) {
                bpm.setText("—");
                status.setText("Subscribed · waiting for valid HR");
            }
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();

        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this); root.setOrientation(1); root.setPadding(dp(20), dp(20), dp(20), dp(24)); root.setBackgroundColor(BG);
        scroll.addView(root); setContentView(scroll);
        root.addView(label("ALKE / HELIO", 26, INK, true));
        root.addView(label("PHASE 01  ·  DIRECT BLE TEST", 12, CYAN, true));
        root.addView(label("Enable Heart Rate Push in Zepp → Device → Helio Strap → Health Monitoring. No unpairing or reset needed.", 15, MUTED, false));
        LinearLayout card = panel(); root.addView(card);
        status = label("Not connected", 15, CYAN, true); card.addView(status);
        bpm = label("—", 76, INK, true); bpm.setGravity(Gravity.CENTER); card.addView(bpm);
        TextView unit = label("LIVE HEART RATE · BPM", 12, MUTED, true); unit.setGravity(Gravity.CENTER); card.addView(unit);
        detail = label("Valid samples: 0", 14, MUTED, false); card.addView(detail);
        scan = button("Scan for Helio", v -> scanRequested()); root.addView(scan);
        disconnect = button("Disconnect", v -> { stopScanning(); closeGatt(); status.setText("Disconnected"); line("User disconnected"); }); root.addView(disconnect);
        results = new LinearLayout(this); results.setOrientation(1); root.addView(results);
        root.addView(label("Connection diagnostics", 17, INK, true));
        root.addView(button("Copy diagnostic log", v -> {
            android.content.ClipboardManager clip = getSystemService(android.content.ClipboardManager.class);
            if (clip != null) clip.setPrimaryClip(ClipData.newPlainText("ALKE Helio BLE log", history.toString()));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }));
        logs = label("", 12, MUTED, false); logs.setTypeface(Typeface.MONOSPACE); root.addView(logs);
        line("Phase 01 · package " + getPackageName());
        line("No health database, network, or background collection");
        main.post(staleTimer);
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        t.setPadding(0, dp(5), 0, dp(5)); if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return t;
    }
    private LinearLayout panel() {
        LinearLayout p = new LinearLayout(this); p.setOrientation(1); p.setPadding(dp(16),dp(14),dp(16),dp(14));
        GradientDrawable shape = new GradientDrawable(); shape.setColor(PANEL); shape.setCornerRadius(dp(18)); p.setBackground(shape);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,dp(12),0,dp(12)); p.setLayoutParams(lp); return p;
    }
    private Button button(String s, View.OnClickListener listener) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); b.setOnClickListener(listener); return b;
    }
    private void line(String s) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        history.append(time).append("  ").append(s).append('\n');
        if (history.length() > 16000) history.delete(0, history.length()-12000);
        logs.setText(history);
    }
    private String[] permissions() {
        return Build.VERSION.SDK_INT >= 31
            ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
            : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }
    private boolean allowed() { for(String p:permissions()) if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED) return false; return true; }
    private void scanRequested() {
        if (!allowed()) { requestPermissions(permissions(), 12); return; }
        if (adapter == null || !adapter.isEnabled()) { status.setText("Turn Bluetooth on"); line("Bluetooth unavailable or disabled"); return; }
        stopScanning(); closeGatt();
        devices.clear(); listed.clear(); results.removeAllViews();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { status.setText("BLE scanner unavailable"); return; }
        try {
            scanning = true;
            scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback);
            status.setText("Scanning nearby HR devices…"); line("Scan started");
            main.postDelayed(stopScanTimer, 15000);
        } catch (RuntimeException ex) { scanning = false; line("Scan error: " + ex.getClass().getSimpleName()); status.setText("Scan failed"); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(request, perms, grants);
        if (request == 12) { if (allowed()) scanRequested(); else { status.setText("Bluetooth permission required"); line("Permission denied"); } }
    }
    private final ScanCallback callback = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) { main.post(() -> found(r)); }
        @Override public void onScanFailed(int code) { main.post(() -> { scanning=false; main.removeCallbacks(stopScanTimer); status.setText("Scan failed: " + code); line("Scan failed: "+code); }); }
    };
    private void found(ScanResult r) {
        if(!scanning || !allowed()) return;
        BluetoothDevice d = r.getDevice(); ScanRecord rec = r.getScanRecord();
        String name = rec == null ? null : rec.getDeviceName();
        if (name == null) { try { name = d.getName(); } catch(SecurityException ignored) {} }
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean named = n.contains("helio") || n.contains("amazfit") || n.contains("zepp");
        boolean hr = rec != null && rec.getServiceUuids() != null && rec.getServiceUuids().contains(new ParcelUuid(HRS));
        if (!named && !hr) return;
        String address = d.getAddress();
        devices.put(address, d);
        if (!listed.add(address)) return;
        final String title = name == null ? "Unnamed HR sensor" : name;
        line("Found " + title + " · HR service advertised=" + hr + " · RSSI " + r.getRssi());
        results.addView(button(title + (hr ? "  ·  HR" : "") + "  ·  " + address.substring(Math.max(0,address.length()-5)), v -> connect(d,title)));
    }
    private void stopScanning() {
        main.removeCallbacks(stopScanTimer);
        if (scanning && scanner != null) try { scanner.stopScan(callback); } catch(RuntimeException ignored) {}
        scanning = false;
    }
    private void connect(BluetoothDevice d, String name) {
        stopScanning(); closeGatt();
        if(!allowed()) return;
        status.setText("Connecting to " + name); line("Connect GATT: "+name);
        try {
            gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) { fail("GATT handle unavailable"); return; }
            main.postDelayed(connectTimer, 22000);
        } catch (RuntimeException e) { fail("Connect error: " + e.getClass().getSimpleName()); }
    }
    private void closeGatt() {
        main.removeCallbacks(connectTimer);
        BluetoothGatt old = gatt; gatt = null; ready = false; lastValid = 0; samples = 0;
        if (old != null) { try { old.disconnect(); } catch(RuntimeException ignored) {} try { old.close(); } catch(RuntimeException ignored) {} }
        if (bpm != null) { bpm.setText("—"); detail.setText("Valid samples: 0"); }
    }
    private void fail(String reason) { closeGatt(); status.setText(reason); line(reason); }
    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g,int code,int state) {
            main.post(() -> {
                if(g != gatt) return;
                line("GATT state " + state + " status " + code);
                if(code != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) { fail("Disconnected · GATT " + code); return; }
                if(state == BluetoothProfile.STATE_CONNECTED) {
                    status.setText("Connected · discovering services");
                    try { if(!g.discoverServices()) fail("Service discovery rejected"); } catch(RuntimeException e) { fail("Service discovery error"); }
                }
            });
        }
        @Override public void onServicesDiscovered(BluetoothGatt g,int code) {
            main.post(() -> {
                if(g != gatt) return;
                if(code != BluetoothGatt.GATT_SUCCESS) { fail("Service discovery failed: "+code); return; }
                for(BluetoothGattService s:g.getServices()) line("Service: "+s.getUuid());
                BluetoothGattService service = g.getService(HRS);
                BluetoothGattCharacteristic ch = service == null ? null : service.getCharacteristic(HRM);
                if(ch == null) { fail("No standard HR service. Enable Heart Rate Push in Zepp."); return; }
                BluetoothGattDescriptor descriptor = ch.getDescriptor(CCCD);
                if(descriptor == null) { fail("HR subscription descriptor missing"); return; }
                int props = ch.getProperties();
                byte[] value = (props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE :
                    (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : null;
                if(value == null) { fail("HR characteristic does not support notifications"); return; }
                try {
                    if(!g.setCharacteristicNotification(ch,true)) { fail("Local HR subscription rejected"); return; }
                    boolean submitted;
                    if(Build.VERSION.SDK_INT >= 33) submitted = g.writeDescriptor(descriptor,value) == BluetoothStatusCodes.SUCCESS;
                    else { descriptor.setValue(value); submitted = g.writeDescriptor(descriptor); }
                    if(!submitted) { fail("HR subscription request rejected"); return; }
                    status.setText("Connected · subscribing to HR"); line("Standard HR service and measurement found; CCCD write queued");
                } catch(RuntimeException e) { fail("HR subscription error: "+e.getClass().getSimpleName()); }
            });
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int code) {
            main.post(() -> {
                if(g != gatt || !CCCD.equals(d.getUuid()) || !HRM.equals(d.getCharacteristic().getUuid())) return;
                if(code != BluetoothGatt.GATT_SUCCESS) { fail("HR subscription refused: "+code); return; }
                ready = true; main.removeCallbacks(connectTimer); status.setText("Subscribed · waiting for valid HR"); line("HR subscription confirmed");
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value) { receive(g,ch,value); }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch) {
            byte[] value=ch.getValue(); if(value!=null) receive(g,ch,value);
        }
        private void receive(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value) {
            if(!HRM.equals(ch.getUuid())) return;
            byte[] copy=value.clone();
            main.post(() -> {
                if(g != gatt) return;
                int hr=HeartRatePacket.bpm(copy);
                if(hr < 0) { bpm.setText("—"); lastValid=0; status.setText("Waiting for valid HR"); return; }
                lastValid=SystemClock.elapsedRealtime(); samples++;
                bpm.setText(String.valueOf(hr)); status.setText("Receiving live HR"); detail.setText("Valid samples: "+samples);
                if(samples==1 || samples%15==0) line("Live HR notification received · sample "+samples);
            });
        }
    };
    @Override protected void onStop() { stopScanning(); closeGatt(); if(status!=null) status.setText("Disconnected · foreground test"); super.onStop(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); stopScanning(); closeGatt(); super.onDestroy(); }
}
