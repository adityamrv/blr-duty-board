package in.adityamrv.dutyboard;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Bridge between the web app's BA positive sheet and the home-screen widget. */
@CapacitorPlugin(name = "BaWidget")
public class BaWidgetPlugin extends Plugin {

    @PluginMethod
    public void getState(PluginCall call) {
        JSObject r = new JSObject();
        r.put("state", BaWidgetProvider.prefs(getContext()).getString("state", ""));
        r.put("open", BaWidgetProvider.prefs(getContext()).getBoolean("open", false));
        call.resolve(r);
    }

    @PluginMethod
    public void setState(PluginCall call) {
        BaWidgetProvider.saveFromApp(getContext(), call.getString("state", ""));
        call.resolve();
    }

    @PluginMethod
    public void clearOpen(PluginCall call) {
        BaWidgetProvider.prefs(getContext()).edit().putBoolean("open", false).apply();
        call.resolve();
    }
}
