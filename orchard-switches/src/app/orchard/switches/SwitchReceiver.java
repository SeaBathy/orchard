package app.orchard.switches;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.util.Log;

/**
 * Switches Wi-Fi or Bluetooth when Orchard asks (an ordered broadcast "app.orchard.switches.SET"
 * with extras "what" = "wifi" | "bluetooth" and "on"). The result goes back as the broadcast's
 * result code: 1 = Android accepted the request, 0 = it refused.
 */
public class SwitchReceiver extends BroadcastReceiver {
    private static final String TAG = "OrchardSwitches";

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        String what = intent.getStringExtra("what");
        boolean on = intent.getBooleanExtra("on", true);
        boolean ok = false;
        try {
            if ("wifi".equals(what)) {
                WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                ok = wifi != null && wifi.setWifiEnabled(on);
            } else if ("bluetooth".equals(what)) {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                ok = adapter != null && (on ? adapter.enable() : adapter.disable());
            }
        } catch (Throwable t) {
            Log.w(TAG, "Could not switch " + what, t);
        }
        Log.i(TAG, what + " -> " + on + ": " + ok);
        if (isOrderedBroadcast()) {
            setResultCode(ok ? 1 : 0);
            Bundle extras = new Bundle();
            extras.putBoolean("ok", ok);
            setResultExtras(extras);
        }
    }
}
