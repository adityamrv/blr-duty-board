package in.adityamrv.dutyboard;

import android.content.Intent;
import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(BaWidgetPlugin.class);   // must come before super.onCreate, which builds the bridge
        markBaOpen(getIntent());
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        markBaOpen(intent);
        super.onNewIntent(intent);
    }

    // Opened from the BA positive widget or its alert: the web app opens its BA sheet when it sees this flag.
    private void markBaOpen(Intent intent) {
        if (intent != null && intent.getBooleanExtra("ba_open", false)) {
            BaWidgetProvider.prefs(this).edit().putBoolean("open", true).apply();
            intent.removeExtra("ba_open");
        }
    }
}
