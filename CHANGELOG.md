# Changelog

## [1.8.2] - 2026-12-28

**Fixes**

- SoftEther: certificate verification now actually loads Android's system CA store. The bundled OpenSSL is built with `no-stdio`, which makes `BIO_new_file()` return NULL; the previous loader therefore read zero certificates and every verified connection failed. CA files are now read directly and parsed through a memory BIO.
- SoftEther: a certificate verification failure no longer hangs through every fallback transport and the reconnect retries. The connection fails immediately, the OpenSSL verification reason (for example "self-signed certificate" or "IP address mismatch") is shown in the app and written to the connection log, and the profile hint explains how to turn verification off for self-signed servers.
- SoftEther: the parallel transport race now stops as soon as every attempt has finished (or one fails certificate verification) instead of waiting for the full timeout, and it no longer falls through to the login stage with an invalid socket.
- SoftEther: public VPN Gate servers tested use a valid Let's Encrypt certificate for `*.opengw.net`, so verification works when the profile uses the server hostname; profiles that use a bare IP address fail hostname verification as expected.

## [1.8.1] - 2026-12-28

**What's new**

- SSTP: on Android 15+ the VPN service now uses the `specialUse` foreground service type instead of `dataSync`, so a tunnel is no longer limited to six hours per day. Older Android releases keep `dataSync`.
- SoftEther: added an optional "Verify SSL Certificate" setting (off by default). It validates the server certificate chain and hostname against Android's trusted CAs. Public VPN Gate servers usually use self-signed certificates, so enabling it will break connections to them.
- VPN passwords are now encrypted with an Android Keystore-backed AES-GCM key before being saved to SharedPreferences; existing plaintext passwords are migrated automatically.
- App data backup and device-to-device transfer are disabled, so VPN profiles and credentials do not leave the device.
- IP and geolocation lookups now use HTTPS only: `http://ip-api.com/json/` was replaced with `https://get.geojs.io/v1/ip/geo.json`, and cleartext HTTP traffic is disabled. Store descriptions now list the services used (`ipwho.is`, `ipapi.co`, `get.geojs.io`, `api.ipify.org`, `icanhazip.com`).

## [1.8.0] - 2026-12-21

**What's new**

- SoftEther: a failed DHCP handshake now aborts the connection instead of using a placeholder IP address.
- SoftEther: cancelling a hanging connect interrupts the native attempt and no longer leaves the service stuck.
- SoftEther: the foreground service takes its notification slot immediately with a stub notification, so Android does not kill a connect in progress.
- OpenSSL updated to the 3.5.10 LTS release, still built from source.
- Flutter 3.50.3, Gradle 9.5.0, AGP 9.3.1 with built-in Kotlin, compileSdk 37.
- Updated AndroidX Core to 1.19.1, kotlinx-coroutines to 1.11.0 and refreshed the pub packages.

**Licensing**

- The vendored SoftEther module is now licensed under GPL-3.0. License files and third-party notices updated.

## [1.7.1] - 2026-10-27

- Automatic update checks are now off by default; use Settings, Update, Check now to look for a release.
- Added the missing license files and third-party notices.
- The VPN itself is unchanged.

## [1.7.0] - 2026-10-20

- SoftEther: route private IPv4 ranges through the tunnel, reconnect automatically after a drop, and wait for the network while the device is offline.
- Energy saving applies to a running SoftEther tunnel without reconnecting.
- Imported CA certificates now take part in SSL verification.
- Fixed SoftEther staying connected after a disconnect, and the connection log growing when logging is off.
- Speed and traffic now arrive in a single native event.
