# Embedded ByeDPI

The only DPI-specific executable packaged by MusicHub 0.6.4 is the official MIT-licensed ByeDPI v0.17.3 Linux/ARM64 static PIE, verified to execute on Android 15. It was taken from the upstream release archive and checked against the GitHub release asset digest before extraction:
https://github.com/hufrea/byedpi/releases/download/v0.17.3/byedpi-17.3-aarch64.tar.gz
Archive SHA-256: d5806504e159e8119ede5af1164a609251b0520cd4483a7db611b6d238b9404b

Extract ciadpi-aarch64 and copy to app/src/main/jniLibs/arm64-v8a/libbyedpi.so. The APK includes the MIT license. No GPL Android wrapper or VpnService is bundled. The standard OkHttp client performs TLS verification with Android's trust store and original YouTube hostname. The external process uses a random localhost port only for the lifetime of an individual request, never changes global proxy settings, and is closed after every request. YouTube sign-in instead owns one loopback SOCKS5 process and a loopback HTTPS CONNECT adapter until the WebView closes. The adapter resolves allowed Google/YouTube domains with Android network DNS, then uses numeric SOCKS5 destinations. The WebView override is cleared before both listeners are stopped. Non-ARM64 devices use ordinary HTTPS.

The Settings button downloads the data-only upstream strategy list from:
https://raw.githubusercontent.com/romanvht/ByeByeDPI/master/app/src/main/assets/proxytest_strategies.list
The app accepts strictly validated compatible options and bounded values; file, daemon, listener, arbitrary data and shell arguments are rejected. The last valid list is saved locally, no binary or executable code is downloaded at runtime. The user can retry on Wi-Fi if GitHub is inaccessible on their provider. Per-network successful configurations and rotation position are private. System VPN detection explicitly checks the app's active default network only (not the list of every device network).
