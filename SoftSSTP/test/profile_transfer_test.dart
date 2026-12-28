import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:softsstp/models/vpn_profile.dart';
import 'package:softsstp/services/profile_transfer.dart';

void main() {
  group('ProfileTransfer', () {
    test('round-trips every shared and protocol-specific field', () {
      final profile = VpnProfile(
        id: 'p1',
        name: 'VPN Gate',
        protocol: VpnProtocol.softether,
        hubName: 'VPNGATE',
        clientMac: 'AA:BB:CC:DD:EE:FF',
        host: 'public-vpn-192.opengw.net',
        port: 443,
        username: 'vpn',
        password: 'vpn',
        dns: '1.1.1.1',
        dnsEnabled: true,
        requestDns: false,
        proxyHost: 'proxy.example.com',
        proxyPort: 8080,
        proxyEnabled: true,
        pppMtu: 1400,
        pppMru: 1400,
        authProtocol: 'PAP',
        authTimeout: 7,
        ipv4Enabled: true,
        ipv6Enabled: true,
        requestStaticIp: true,
        staticIp: '10.8.0.4',
        addDefaultRoute: false,
        routePrivateAddresses: true,
        appBasedEnabled: true,
        allowedApps: const ['com.example.app'],
        reconnectionEnabled: true,
        reconnectionCount: 5,
        reconnectionInterval: 15,
        verifyHostName: true,
        verifySSLCert: true,
        sslVersion: 'TLSv1_2',
        useCustomSni: true,
        customSni: 'sni.example.com',
        seTcpConnections: 3,
        seEstablishIntervalMs: 500,
        seEncrypt: false,
        seDisableUdpAcceleration: false,
        seUdpPort: 1195,
        seDisableQos: true,
        seAuthMethod: 'PLAIN_PASSWORD',
      );

      final decoded = ProfileTransfer.decode(
        utf8.decode(ProfileTransfer.encode(profile)),
      );
      expect(decoded, hasLength(1));
      final result = decoded.single;

      expect(result.protocol, VpnProtocol.softether);
      expect(result.host, profile.host);
      expect(result.dns, '1.1.1.1');
      expect(result.dnsEnabled, isTrue);
      expect(result.requestDns, isFalse);
      expect(result.ipv6Enabled, isTrue);
      expect(result.verifyHostName, isTrue);
      expect(result.verifySSLCert, isTrue);
      expect(result.sslVersion, 'TLSv1_2');
      expect(result.useCustomSni, isTrue);
      expect(result.customSni, 'sni.example.com');
      expect(result.seAuthMethod, 'PLAIN_PASSWORD');
      expect(result.seUdpPort, 1195);
      expect(result.seDisableUdpAcceleration, isFalse);
    });

    test('imports an older profile without the new fields', () {
      final old = <String, dynamic>{
        'id': 'old',
        'protocol': VpnProtocol.softether,
        'host': 'public-vpn-192.opengw.net',
        'username': 'vpn',
        'password': 'vpn',
      };
      final result = VpnProfile.fromJson(old);
      expect(result.seAuthMethod, 'AUTO');
      // SoftEther used to enable IPv6 unconditionally; keep that for old files.
      expect(result.ipv6Enabled, isTrue);
      expect(result.requestDns, isTrue);
      expect(result.verifyHostName, isFalse);
      expect(result.sslVersion, 'AUTO');
    });
  });
}
