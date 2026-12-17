package app.photoshare;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;

final class LanKeepAwake implements AutoCloseable {
    private final PowerManager.WakeLock cpu;
    private final WifiManager.WifiLock wifi;

    LanKeepAwake(Context context, InetAddress address, String session) {
        String tag = "PhotoShare:" + session;
        cpu = keepCpuAwake(context, tag);
        wifi = keepWifiAwake(context, address, tag);
    }

    static boolean isBatteryExempt(Context context) {
        PowerManager manager = context.getSystemService(PowerManager.class);
        return manager != null && manager.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    @SuppressLint("WakelockTimeout")
    private static PowerManager.WakeLock keepCpuAwake(Context context, String tag) {
        PowerManager manager = context.getSystemService(PowerManager.class);
        if (manager == null) return null;
        try {
            PowerManager.WakeLock lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag);
            lock.setReferenceCounted(false);
            // The user controls the work session. Its foreground service owns and releases the lock.
            lock.acquire();
            return lock;
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "CPU wake lock unavailable", unavailable);
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static WifiManager.WifiLock keepWifiAwake(Context context, InetAddress address, String tag) {
        // On Android 14 this mode was replaced by one that is effective only with the screen on.
        if (Build.VERSION.SDK_INT >= 34) return null;
        try {
            NetworkInterface device = NetworkInterface.getByInetAddress(address);
            if (device == null || !device.getName().matches("(wlan|swlan)[0-9]+")) return null;
            WifiManager manager = context.getApplicationContext().getSystemService(WifiManager.class);
            if (manager == null) return null;
            WifiManager.WifiLock lock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, tag);
            lock.setReferenceCounted(false);
            lock.acquire();
            return lock;
        } catch (IOException | RuntimeException unavailable) {
            Log.w("PhotoShare", "Wi-Fi wake lock unavailable", unavailable);
            return null;
        }
    }

    @Override public void close() {
        try {
            if (wifi != null && wifi.isHeld()) wifi.release();
        } finally {
            if (cpu != null && cpu.isHeld()) cpu.release();
        }
    }
}
