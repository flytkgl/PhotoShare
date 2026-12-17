package app.photoshare;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/** Read-only NDEF web tag, enabled only while a QR panel is open. */
public final class NfcWebTagService extends HostApduService {
    private record Offer(String album, String url, byte[] message,
                         Runnable onReaderConnected, Runnable onLinkRead, Runnable onReadInterrupted) {}

    // Activity and HostApduService callbacks are both delivered on the app's main thread.
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Offer offered;
    private Offer reader;
    private NdefTag tag;
    private boolean linkRead;

    static void offer(String album, String url, Runnable onReaderConnected,
                      Runnable onLinkRead, Runnable onReadInterrupted) {
        byte[] message = new NdefMessage(NdefRecord.createUri(url)).toByteArray();
        offered = new Offer(album, url, message, onReaderConnected, onLinkRead, onReadInterrupted);
    }

    static void withdraw() { offered = null; }

    static boolean hasOffer() { return offered != null; }

    static void setEnabled(Context context, ComponentName component, boolean enabled) {
        PackageManager packages = context.getPackageManager();
        int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        if (packages.getComponentEnabledSetting(component) != state) {
            packages.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP);
        }
    }

    @Override public byte[] processCommandApdu(byte[] command, Bundle extras) {
        Offer current = offered;
        if (current == null) {
            // A process that was killed while sharing may still have the web tag enabled.
            MAIN.post(() -> {
                if (hasOffer()) return;
                try {
                    setEnabled(this, new ComponentName(this, NfcWebTagService.class), false);
                } catch (RuntimeException unavailable) {
                    Log.w("PhotoShare", "Could not clear an idle NFC route", unavailable);
                }
            });
            return NdefTag.status(0x6a82);
        }
        if (!current.url().equals(ShareService.state(current.album()).url())) {
            return NdefTag.status(0x6a82);
        }
        if (reader != current) {
            reader = current;
            linkRead = false;
            tag = new NdefTag(current.message(), () -> {
                linkRead = true;
                postUpdate(current, current.onLinkRead());
            });
            postUpdate(current, current.onReaderConnected());
        }
        return tag.process(command);
    }

    @Override public void onDeactivated(int reason) {
        if (reader != null && !linkRead) postUpdate(reader, reader.onReadInterrupted());
        reader = null;
        tag = null;
    }

    private static void postUpdate(Offer current, Runnable update) {
        // HostApduService sends the returned response before processing the next main-thread task.
        MAIN.post(() -> {
            if (current == offered) update.run();
        });
    }
}
