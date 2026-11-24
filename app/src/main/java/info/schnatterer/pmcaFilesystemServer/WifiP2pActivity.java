package info.schnatterer.pmcaFilesystemServer;

import android.annotation.TargetApi;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Loaded only for Android API 14+ cameras exposing Sony's newer wifip2p service. */
@TargetApi(14)
public class WifiP2pActivity extends BaseActivity {
    private WifiManager wifi;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private Method directMethod;
    private HttpServer server;
    private TextView text;
    private final Handler handler = new Handler();
    private Runnable timeout;
    private boolean active, registered, failed, directRequested, directEnabled, p2pEnabled, groupRequested, serverStarted;
    private int generation;
    private String ssid, password, address, setupError;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.log);
        text = (TextView) findViewById(R.id.logView);
        wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        Object service = getSystemService(Context.WIFI_P2P_SERVICE);
        try {
            if (!(service instanceof WifiP2pManager)) {
                setupError = "No wifip2p service on this camera";
                return;
            }
            manager = (WifiP2pManager) service;
            // Sony's extension is absent from the Android SDK; use its documented stub signature.
            directMethod = service.getClass().getMethod("setDirectEnabled", WifiP2pManager.Channel.class,
                    boolean.class, WifiP2pManager.ActionListener.class);
            logStep("P2P manager: " + service.getClass().getName());
            server = new HttpServer(this);
        } catch (NoSuchMethodException e) {
            setupError = "wifip2p service lacks Sony setDirectEnabled: " + service.getClass().getName();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        generation++;
        failed = directRequested = directEnabled = p2pEnabled = groupRequested = serverStarted = false;
        ssid = password = address = null;
        try {
            if (!openChannel()) {
                fail(setupError == null ? "Cannot open P2P channel" : setupError);
                return;
            }
            active = true;
            IntentFilter filter = new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
            registerReceiver(receiver, filter);
            registered = true;
            setAutoPowerOffMode(false);
            final int session = generation;
            timeout = new Runnable() {
                @Override
                public void run() {
                    if (current(session)) startupTimedOut();
                }
            };
            handler.postDelayed(timeout, 30000);
            logStep("Enabling Wi-Fi (P2P)");
            if (!enableWifi() && !isWifiEnabled()) {
                fail("Wi-Fi enable request failed");
            } else if (isWifiEnabled()) {
                wifiEnabled();
            }
        } catch (Exception e) {
            fail("P2P startup: " + cause(e));
        } catch (LinkageError e) {
            fail("P2P API unavailable: " + e);
        }
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!active || failed) return;
            try {
                String action = intent.getAction();
                if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action)) {
                    if (intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) == WifiManager.WIFI_STATE_ENABLED) {
                        wifiEnabled();
                    }
                } else if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(action)) {
                    p2pStateChanged(intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                            == WifiP2pManager.WIFI_P2P_STATE_ENABLED);
                } else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(action)) {
                    readNetwork();
                }
            } catch (Exception e) {
                fail("P2P event: " + cause(e));
            } catch (LinkageError e) {
                fail("P2P event API unavailable: " + e);
            }
        }
    };

    protected void wifiEnabled() throws Exception {
        if (!active || failed || directRequested) return;
        directRequested = true;
        logStep("Wi-Fi enabled; enabling Sony Direct mode");
        setDirectMode(true, listener(true));
    }

    protected void p2pStateChanged(boolean enabled) throws Exception {
        if (!active || failed) return;
        p2pEnabled = enabled;
        if (enabled) logStep("P2P enabled");
        maybeCreateGroup();
    }

    private void maybeCreateGroup() throws Exception {
        if (!active || failed || !directEnabled || !p2pEnabled || groupRequested) return;
        groupRequested = true;
        logStep("Creating P2P group");
        createGroup(listener(false));
    }

    private WifiP2pManager.ActionListener listener(final boolean enablingDirect) {
        final int session = generation;
        return new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                if (!current(session)) return;
                try {
                    if (enablingDirect) {
                        directEnabled = true;
                        logStep("Sony Direct mode enabled; waiting for P2P readiness");
                        maybeCreateGroup();
                    } else {
                        logStep("P2P group creation accepted");
                        readNetwork();
                    }
                } catch (Exception e) {
                    fail("P2P operation: " + cause(e));
                }
            }

            @Override
            public void onFailure(int reason) {
                if (current(session)) {
                    fail((enablingDirect ? "Enable Direct" : "Create group") + " failed, reason=" + reason
                            + " (0=error, 1=unsupported, 2=busy)");
                }
            }
        };
    }

    private void readNetwork() {
        if (!active || failed || !groupRequested || serverStarted) return;
        final int session = generation;
        requestNetwork(new WifiP2pManager.GroupInfoListener() {
            @Override
            public void onGroupInfoAvailable(WifiP2pGroup group) {
                if (!current(session) || group == null) return;
                if (!group.isGroupOwner()) {
                    // The first group-info reply can precede completed group formation.
                    return;
                }
                ssid = group.getNetworkName();
                password = group.getPassphrase();
                maybeStartServer();
            }
        }, new WifiP2pManager.ConnectionInfoListener() {
            @Override
            public void onConnectionInfoAvailable(WifiP2pInfo info) {
                if (!current(session) || info == null || !info.groupFormed) return;
                if (!info.isGroupOwner) {
                    fail("Camera did not become the P2P group owner");
                    return;
                }
                if (info.groupOwnerAddress != null) address = info.groupOwnerAddress.getHostAddress();
                maybeStartServer();
            }
        });
    }

    private void maybeStartServer() {
        if (!active || failed || serverStarted || ssid == null || password == null || address == null
                || ssid.length() == 0 || password.length() == 0) return;
        try {
            startServer();
            serverStarted = true;
            handler.removeCallbacks(timeout);
            log("SSID: " + ssid);
            log("Key: " + password);
            logStep("Server URL: http://" + address + ":" + HttpServer.PORT + "/");
        } catch (IOException e) {
            stopServer();
            fail("HTTP server start: " + e.getMessage());
        }
    }

    protected void startupTimedOut() {
        if (active && !serverStarted) fail("P2P startup timed out. Exit with MENU and retry.");
    }

    private boolean current(int session) {
        return active && !failed && session == generation;
    }

    private void fail(String message) {
        failed = true;
        if (timeout != null) handler.removeCallbacks(timeout);
        log("Error: " + message);
        recordFailure(message);
    }

    protected void recordFailure(String message) {
        Logger.error("Wi-Fi P2P: " + message);
    }

    protected void logStep(String message) {
        log(message);
        Logger.info("Wi-Fi P2P: " + message);
    }

    @Override
    protected void onPause() {
        super.onPause();
        active = false;
        generation++;
        if (timeout != null) handler.removeCallbacks(timeout);
        if (registered) {
            logStep("Stopping P2P session");
            unregisterReceiver(receiver);
            registered = false;
            if (serverStarted) stopServer();
            serverStarted = false;
            try {
                if (groupRequested) removeGroup();
            } catch (RuntimeException e) {
                recordFailure("Remove group: " + e);
            }
            try {
                if (directRequested) setDirectMode(false, null);
            } catch (Exception e) {
                recordFailure("Disable Direct: " + cause(e));
            }
            disableWifi();
            setAutoPowerOffMode(true);
        }
    }

    protected boolean openChannel() {
        if (manager == null || directMethod == null || wifi == null) return false;
        if (channel != null) return true;
        channel = manager.initialize(this, Looper.getMainLooper(), new WifiP2pManager.ChannelListener() {
            @Override
            public void onChannelDisconnected() {
                channel = null;
                if (active) fail("P2P channel disconnected");
            }
        });
        return channel != null;
    }

    protected boolean enableWifi() { return wifi.setWifiEnabled(true); }
    protected boolean isWifiEnabled() { return wifi.isWifiEnabled(); }
    protected void disableWifi() { wifi.setWifiEnabled(false); }
    protected void setDirectMode(boolean enabled, WifiP2pManager.ActionListener listener) throws Exception {
        directMethod.invoke(manager, channel, enabled, listener);
    }
    protected void createGroup(WifiP2pManager.ActionListener listener) { manager.createGroup(channel, listener); }
    protected void removeGroup() { manager.removeGroup(channel, null); }
    protected void requestNetwork(WifiP2pManager.GroupInfoListener group, WifiP2pManager.ConnectionInfoListener info) {
        manager.requestGroupInfo(channel, group);
        manager.requestConnectionInfo(channel, info);
    }
    protected void startServer() throws IOException { server.start(); }
    protected void stopServer() { server.stop(); }
    protected void log(String message) { text.append(message + "\n"); }

    private String cause(Exception error) {
        Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                ? error.getCause() : error;
        return cause.toString();
    }
}
