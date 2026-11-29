# Wi-Fi Direct: legacy and newer Sony services

## Why the A7II reported an unavailable service

The first Wi-Fi Direct implementation only used Sony's `wifi-direct` service
(`com.sony.wifi.direct.DirectManager`). On the tested A7II, firmware 4.01 / Sony
platform 2.10, lookup returned null with both application and activity contexts.
Calling `setDirectEnabled(true)` without checking that result caused the
reported `NullPointerException` in `onResume`.

Version 0.2.2 guarded that failure, but did not add another radio implementation.
Its unavailable-service message therefore did not prove that the camera lacked
Wi-Fi Direct hardware or a newer API.

The pinned OpenMemories stubs also expose Sony's
[`WifiP2pExtManager`](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/stubs/src/main/jasmin/com/sony/wifi/p2p/WifiP2pExtManager.j),
added in **Sony API revision 8**, under the **`wifip2p`** service. It extends the
Android `WifiP2pManager` and adds an asynchronous
`setDirectEnabled(Channel, boolean, ActionListener)` method. This is distinct
from the older `wifi-direct` service. The A7II reports revision 10, making it a
candidate for this newer path. The user subsequently confirmed that version
0.2.3-phaseA Wi-Fi Direct works on the A7II.

## Version 0.2.3 behavior

The existing **Wi-Fi Direct menu entry** selects the appropriate screen:

1. Use the legacy service when available, preserving the older implementation.
2. When legacy lookup is null, Android SDK is at least 14, and `wifip2p` exists,
   launch the separate `WifiP2pActivity`.
3. If neither service is available, show an error without starting networking.

The newer activity is launched by class name only after the SDK/service checks.
The legacy activity does not reference Android P2P classes in its field or
method types. Android API 10 remains the APK minimum; the newer implementation
does not replace the legacy path needed for old PMCA bodies. Actual platform
1.1 behavior still requires the NEX-5R test.

The newer sequence is deliberately asynchronous:

1. Open a P2P channel and register state receivers.
2. Enable Wi-Fi and wait until it is enabled.
3. Request Sony Direct mode through its known extension method, using reflection
   on the actual service object rather than assuming the legacy manager type.
4. Wait for Direct enable acknowledgement and P2P enabled state, in either order.
5. Create one group, then request group and connection information.
6. Once the camera is confirmed as group owner and the SSID, passphrase, and
   owner address are available, start HTTP and display the connection details.

The displayed IP comes from connection information; the new path does not
assume `192.168.122.1`. Duplicate broadcasts do not create duplicate groups or
servers. Callback generations prevent an old paused session from changing a
new session. Startup times out after 30 seconds with an error instead of
waiting silently forever.

MENU/back requests normal activity cleanup: unregister receivers, stop HTTP,
request group removal and Direct disable, turn Wi-Fi off, and restore normal
auto-power-off mode. Group/Direct shutdown requests are asynchronous; their
effect needs hardware testing, especially when immediately reopening the mode.
No network-name customization or saved-configuration update is requested.

## Test on the A7II

1. Build `make apk-release-signed` with the usual Java 8 / Android SDK paths, or
   use the built `app/build/outputs/apk/releaseSigned/app-releaseSigned.apk`.
   Install through the usual PMCA workflow. Check version **0.2.3-phaseA**.
2. Choose **Wi-Fi Direct**. On the new screen, expect a `P2P manager:` class name
   followed by Wi-Fi/Direct/P2P/group progress. Wait up to 30 seconds.
3. If successful, join the displayed SSID using its key and run the computer
   photo query utility against the **displayed server URL**.
4. Exit using MENU/back. Verify the network disappears, then reopen Wi-Fi Direct
   and repeat. Also verify normal Wi-Fi mode still works.
5. If unsuccessful, share the latest **`PMCAFS/LOG.TXT`** and the visible error.
   Native action failures show a reason number (0=error, 1=unsupported, 2=busy).
   Do not share the displayed passphrase.

The log records the manager class, startup stages, errors, and shutdown request.
SSID/passphrase display uses a separate on-screen-only path; the key is not
written by the new P2P logging code. The log is appended across runs, so use the
latest session when reporting results.

## Validation scope and references

Host tests exercise redirection away from the legacy activity, waiting for
Wi-Fi/P2P acknowledgements, duplicate events, group-info readiness, HTTP failure,
timeouts, cleanup requests, and stale callbacks. Android framework and radio
operations are mocked; these are **not hardware connectivity tests**. The SDK
stubs and other camera implementations establish the API shape, not success on
this A7II. A successful new-path A7II result was subsequently reported by the
user; repeated teardown/reopen and older-body compatibility still need testing.

References:

- [Pinned Sony extension stub](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/stubs/src/main/jasmin/com/sony/wifi/p2p/WifiP2pExtManager.j).
- [SonyConnect newer-radio implementation](https://github.com/BI2QFA/SonyConnect/blob/359d010be666082c9ddc48db9c5d4156015dacae/Camera/app/src/main/java/io/github/bi2qfa/sonyconnect/radio/RadioWrapperJb.java), which also uses Sony Direct enable followed by standard P2P group creation.
- [An A6300 report using the newer service](https://github.com/voxivoid/recipe-lab-sony-pmca/pull/137); this is a different camera, not evidence of an A7II test.
- [Native photo API and computer utility](native-photo-api.md).
