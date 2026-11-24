package info.schnatterer.pmcaFilesystemServer;

import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;

import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Native radio operations are replaced; tests cover sequencing and stale callbacks, not hardware. */
public class WifiP2pActivityTest {
    @Test
    public void waitsForWifiDirectAcknowledgementAndP2pBeforeCreatingGroup() throws Exception {
        TestActivity activity = new TestActivity();
        activity.onResume();
        assertEquals(0, activity.directRequests);
        activity.wifiEnabled();
        activity.wifiEnabled();
        assertEquals(1, activity.directRequests);
        activity.p2pStateChanged(true);
        assertEquals(0, activity.groups);
        activity.directListener.onSuccess();
        assertEquals(1, activity.groups);
        activity.p2pStateChanged(true);
        assertEquals(1, activity.groups);
        activity.groupListener.onSuccess();
        assertEquals(0, activity.servers);
        activity.infoListener.onConnectionInfoAvailable(ownerInfo());
        assertEquals(0, activity.servers);
        activity.networkListener.onGroupInfoAvailable(new OwnerGroup());
        assertEquals(1, activity.servers);
        assertTrue(activity.messages.contains("Server URL: http://192.168.122.1:8080/"));
        for (String step : activity.steps) assertFalse(step.contains("test-only-password"));
        activity.networkListener.onGroupInfoAvailable(new OwnerGroup());
        assertEquals(1, activity.servers);
        activity.onPause();
        assertEquals(1, activity.stoppedServers);
        assertEquals(1, activity.removedGroups);
        assertEquals(1, activity.directStops);
        assertEquals(1, activity.wifiStops);
    }

    @Test
    public void alsoHandlesDirectAcknowledgementBeforeP2pBroadcast() throws Exception {
        TestActivity activity = new TestActivity();
        activity.onResume();
        activity.wifiEnabled();
        activity.directListener.onSuccess();
        assertEquals(0, activity.groups);
        activity.p2pStateChanged(true);
        assertEquals(1, activity.groups);
        activity.onPause();
    }

    @Test
    public void incompleteGroupInfoDoesNotFailBeforeFormationFinishes() throws Exception {
        TestActivity activity = new TestActivity();
        activity.onResume();
        activity.wifiEnabled();
        activity.directListener.onSuccess();
        activity.p2pStateChanged(true);
        activity.groupListener.onSuccess();
        activity.networkListener.onGroupInfoAvailable(new WifiP2pGroup() {
            @Override public boolean isGroupOwner() { return false; }
        });
        assertTrue(activity.errors.isEmpty());
        assertEquals(0, activity.servers);
        activity.infoListener.onConnectionInfoAvailable(ownerInfo());
        activity.networkListener.onGroupInfoAvailable(new OwnerGroup());
        assertEquals(1, activity.servers);
        activity.onPause();
    }

    @Test
    public void failedEnableAndTimeoutDoNotStartHttpOrCreateGroups() throws Exception {
        TestActivity activity = new TestActivity();
        activity.onResume();
        activity.wifiEnabled();
        activity.directListener.onFailure(2);
        activity.p2pStateChanged(true);
        assertEquals(0, activity.groups);
        assertTrue(activity.errors.get(0).contains("reason=2"));
        activity.onPause();

        activity.onResume();
        activity.wifiEnabled();
        activity.startupTimedOut();
        activity.directListener.onSuccess();
        activity.p2pStateChanged(true);
        assertEquals(0, activity.groups);
        assertEquals(0, activity.servers);
        activity.onPause();
    }

    @Test
    public void callbacksFromPausedSessionCannotAffectNewSession() throws Exception {
        TestActivity activity = new TestActivity();
        activity.onResume();
        activity.wifiEnabled();
        WifiP2pManager.ActionListener oldListener = activity.directListener;
        activity.onPause();
        activity.onResume();
        oldListener.onSuccess();
        activity.p2pStateChanged(true);
        assertEquals(0, activity.groups);
        activity.wifiEnabled();
        activity.directListener.onSuccess();
        assertEquals(1, activity.groups);
        activity.onPause();
    }

    @Test
    public void unavailableChannelHasNoRadioOrReceiverSideEffects() {
        TestActivity activity = new TestActivity();
        activity.channelAvailable = false;
        activity.onResume();
        activity.onPause();
        assertEquals(0, activity.registrations);
        assertEquals(0, activity.wifiStops);
        assertEquals(0, activity.directRequests);
        assertEquals(1, activity.errors.size());
    }

    @Test
    public void httpFailureIsReportedWithoutDisplayingReadyUrl() throws Exception {
        TestActivity activity = new TestActivity();
        activity.httpFailure = true;
        activity.onResume();
        activity.wifiEnabled();
        activity.directListener.onSuccess();
        activity.p2pStateChanged(true);
        activity.groupListener.onSuccess();
        activity.networkListener.onGroupInfoAvailable(new OwnerGroup());
        activity.infoListener.onConnectionInfoAvailable(ownerInfo());
        assertTrue(activity.errors.get(0).contains("HTTP server start"));
        assertEquals(1, activity.stoppedServers);
        for (String message : activity.messages) assertFalse(message.startsWith("Server URL:"));
        activity.onPause();
    }

    private static WifiP2pInfo ownerInfo() throws Exception {
        WifiP2pInfo info = new WifiP2pInfo();
        info.groupFormed = true;
        info.isGroupOwner = true;
        info.groupOwnerAddress = InetAddress.getByName("192.168.122.1");
        return info;
    }

    private static final class OwnerGroup extends WifiP2pGroup {
        @Override public boolean isGroupOwner() { return true; }
        @Override public String getNetworkName() { return "DIRECT-TEST"; }
        @Override public String getPassphrase() { return "test-only-password"; }
    }

    private static final class TestActivity extends WifiP2pActivity {
        final List<String> messages = new ArrayList<String>();
        final List<String> steps = new ArrayList<String>();
        final List<String> errors = new ArrayList<String>();
        boolean channelAvailable = true;
        boolean httpFailure;
        int registrations, directRequests, directStops, groups, removedGroups, servers, stoppedServers, wifiStops;
        WifiP2pManager.ActionListener directListener, groupListener;
        WifiP2pManager.GroupInfoListener networkListener;
        WifiP2pManager.ConnectionInfoListener infoListener;

        @Override protected boolean openChannel() { return channelAvailable; }
        @Override protected boolean enableWifi() { return true; }
        @Override protected boolean isWifiEnabled() { return false; }
        @Override protected void disableWifi() { wifiStops++; }
        @Override protected void setAutoPowerOffMode(boolean enable) { }
        @Override protected void log(String message) { messages.add(message); }
        @Override protected void logStep(String message) { steps.add(message); log(message); }
        @Override protected void recordFailure(String message) { errors.add(message); }
        @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
            registrations++;
            return null;
        }
        @Override public void unregisterReceiver(BroadcastReceiver receiver) { registrations--; }
        @Override protected void setDirectMode(boolean enabled, WifiP2pManager.ActionListener listener) {
            if (enabled) {
                directRequests++;
                directListener = listener;
            } else {
                directStops++;
            }
        }
        @Override protected void createGroup(WifiP2pManager.ActionListener listener) {
            groups++;
            groupListener = listener;
        }
        @Override protected void removeGroup() { removedGroups++; }
        @Override protected void requestNetwork(WifiP2pManager.GroupInfoListener group,
                                                WifiP2pManager.ConnectionInfoListener info) {
            networkListener = group;
            infoListener = info;
        }
        @Override protected void startServer() throws IOException {
            if (httpFailure) throw new IOException("test port busy");
            servers++;
        }
        @Override protected void stopServer() { stoppedServers++; }
    }
}
