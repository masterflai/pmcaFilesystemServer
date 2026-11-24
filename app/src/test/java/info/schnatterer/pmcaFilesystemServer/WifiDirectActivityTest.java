package info.schnatterer.pmcaFilesystemServer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Exercises only context selection and early lifecycle exits; no real Sony radio calls. */
public class WifiDirectActivityTest {
    @Test
    public void sonyServiceIsLookedUpOnActivityNotApplicationContext() {
        TestActivity activity = new TestActivity();
        activity.onCreate(null);
        assertTrue(activity.services.contains("wifi-direct"));
        assertFalse(activity.applicationServices.contains("wifi-direct"));
        assertTrue(activity.applicationServices.contains(Context.WIFI_SERVICE));
    }

    @Test
    public void missingDirectServiceDoesNotStartOrTearDownAnUnstartedServer() {
        TestActivity activity = new TestActivity();
        activity.onCreate(null);
        activity.onResume();
        assertTrue(activity.message.contains("Wi-Fi Direct service is unavailable"));
        assertEquals(0, activity.registrations);
        activity.onPause();
        assertEquals(0, activity.unregistrations);
        assertEquals(0, activity.powerModeChanges);
    }

    @Test
    public void pauseBeforeSuccessfulResumeDoesNotUnregisterReceivers() {
        TestActivity activity = new TestActivity();
        activity.onCreate(null);
        activity.onPause();
        assertEquals(0, activity.unregistrations);
    }

    @Test
    public void redirectToNewerP2pDoesNotStartLegacyLifecycle() {
        TestActivity activity = new TestActivity();
        activity.p2pFallback = true;
        activity.onCreate(null);
        activity.onResume();
        activity.onPause();
        assertNull(activity.message);
        assertEquals(0, activity.registrations);
        assertEquals(0, activity.unregistrations);
    }

    private static final class TestActivity extends WifiDirectActivity {
        final List<String> services = new ArrayList<String>();
        final List<String> applicationServices = new ArrayList<String>();
        int registrations;
        int unregistrations;
        int powerModeChanges;
        String message;
        boolean p2pFallback;
        final Context application = new ContextWrapper(null) {
            @Override
            public Object getSystemService(String name) {
                applicationServices.add(name);
                return null;
            }
        };

        @Override
        public Object getSystemService(String name) {
            services.add(name);
            return null;
        }

        @Override
        public Context getApplicationContext() {
            return application;
        }

        @Override
        protected boolean openP2pActivityIfAvailable() {
            return p2pFallback;
        }

        @Override
        public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
            registrations++;
            return null;
        }

        @Override
        public void unregisterReceiver(BroadcastReceiver receiver) {
            unregistrations++;
        }

        @Override
        protected void setAutoPowerOffMode(boolean enable) {
            powerModeChanges++;
        }

        @Override
        protected void log(String message) {
            this.message = message;
        }
    }
}
