package app.photoshare;

import android.app.Activity;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.nfc.cardemulation.CardEmulation;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

final class NfcShare {
    private static final int[] WEB_ROUTE_RETRY_DELAYS = {1000, 3000, 7000};

    private final Activity activity;
    private final NfcAdapter adapter;
    private final ComponentName webTag;
    private final Handler main = new Handler(Looper.getMainLooper());
    private CardEmulation preferred;
    private Runnable webRouteRetry;
    private boolean offering;
    private boolean webTagReady;
    private boolean discoveryChanged;

    NfcShare(Activity activity) {
        this.activity = activity;
        webTag = new ComponentName(activity, NfcWebTagService.class);
        adapter = activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)
                ? NfcAdapter.getDefaultAdapter(activity) : null;
        if (supported() && !NfcWebTagService.hasOffer()) setWebTagEnabled(false);
    }

    boolean supported() { return adapter != null; }

    private boolean enabled() { return supported() && adapter.isEnabled(); }

    boolean webTagReady() { return webTagReady; }

    boolean start(String album, String url, Runnable onWebTagReady,
                  Runnable onReaderConnected, Runnable onLinkRead, Runnable onReadInterrupted) {
        if (!enabled()) return false;
        if (offering) return true;
        CardEmulation card;
        try {
            card = CardEmulation.getInstance(adapter);
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not enable NFC album sharing", unavailable);
            return false;
        }
        NfcWebTagService.offer(album, url, onReaderConnected, onLinkRead, onReadInterrupted);
        offering = true;
        setWebTagEnabled(true);
        preferListening();
        webTagReady = preferWebTag(card);
        if (!webTagReady) retryWebTag(card, onWebTagReady, 0);
        return true;
    }

    void stop() {
        if (!offering) return;
        offering = false;
        webTagReady = false;
        NfcWebTagService.withdraw();
        if (webRouteRetry != null) {
            main.removeCallbacks(webRouteRetry);
            webRouteRetry = null;
        }
        if (preferred != null) {
            try {
                preferred.unsetPreferredService(activity);
            } catch (RuntimeException unavailable) {
                Log.w("PhotoShare", "Could not clear preferred NFC service", unavailable);
            }
            preferred = null;
        }
        setWebTagEnabled(false);
        restoreDiscovery();
    }

    private boolean preferWebTag(CardEmulation card) {
        try {
            if (card.setPreferredService(activity, webTag)) preferred = card;
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not prefer the album NFC route", unavailable);
        }
        try {
            return card.isDefaultServiceForAid(webTag, NdefTag.AID)
                    || card.isDefaultServiceForAid(webTag, NdefTag.LEGACY_AID);
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not check the web tag route", unavailable);
            return false;
        }
    }

    private void retryWebTag(CardEmulation card, Runnable onWebTagReady, int attempt) {
        if (attempt == WEB_ROUTE_RETRY_DELAYS.length) return;
        webRouteRetry = () -> {
            webRouteRetry = null;
            if (!offering || !enabled()) return;
            webTagReady = preferWebTag(card);
            if (webTagReady) onWebTagReady.run();
            else retryWebTag(card, onWebTagReady, attempt + 1);
        };
        main.postDelayed(webRouteRetry, WEB_ROUTE_RETRY_DELAYS[attempt]);
    }

    private void setWebTagEnabled(boolean enabled) {
        try {
            NfcWebTagService.setEnabled(activity, webTag, enabled);
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not change the web tag route", unavailable);
        }
    }

    private void preferListening() {
        if (Build.VERSION.SDK_INT < 35) return;
        try {
            adapter.setDiscoveryTechnology(activity, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP);
            discoveryChanged = true;
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not pause NFC polling on this phone", unavailable);
        }
    }

    private void restoreDiscovery() {
        if (Build.VERSION.SDK_INT < 35 || !discoveryChanged) return;
        discoveryChanged = false;
        try {
            adapter.resetDiscoveryTechnology(activity);
        } catch (RuntimeException unavailable) {
            Log.w("PhotoShare", "Could not restore NFC discovery", unavailable);
        }
    }
}
