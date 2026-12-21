# Changelog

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
