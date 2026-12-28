import 'package:flutter/material.dart';
import 'package:provider/provider.dart';
import '../models/app_list_preset.dart';
import '../models/vpn_profile.dart';
import '../providers/vpn_provider.dart';
import '../theme/app_theme.dart';
import 'apps_screen.dart';

class ProfileSettingsScreen extends StatefulWidget {
  /// The profile being edited, or null to create a brand new one. A new profile
  /// is only added to the list once the user presses Save.
  final String? profileId;

  const ProfileSettingsScreen({super.key, this.profileId});

  @override
  State<ProfileSettingsScreen> createState() => _ProfileSettingsScreenState();
}

class _ProfileSettingsScreenState extends State<ProfileSettingsScreen> {
  final _formKey = GlobalKey<FormState>();
  final _nameController = TextEditingController();
  final _hostController = TextEditingController();
  final _portController = TextEditingController();
  final _usernameController = TextEditingController();
  final _passwordController = TextEditingController();
  final _dnsController = TextEditingController();
  final _proxyHostController = TextEditingController();
  final _proxyPortController = TextEditingController();
  final _sniController = TextEditingController();
  final _mtuController = TextEditingController();
  final _mruController = TextEditingController();
  final _authTimeoutController = TextEditingController();
  final _staticIpController = TextEditingController();
  final _reconnectionCountController = TextEditingController();
  final _reconnectionIntervalController = TextEditingController();
  final _hubController = TextEditingController();
  final _clientMacController = TextEditingController();

  // SoftEther session options (Windows-client equivalents).
  final _seTcpConnectionsController = TextEditingController();
  final _seIntervalController = TextEditingController();
  bool _seEncrypt = true;
  bool _seDisableUdpAcceleration = true;
  bool _seDisableQos = false;
  String _seAuthMethod = 'AUTO';

  int _selectedColorIndex = 0;

  bool _obscurePassword = true;
  bool _dnsEnabled = false;
  bool _requestDns = true;
  bool _proxyEnabled = false;
  bool _verifyHostName = false;
  bool _verifySSLCert = false;
  String _sslVersion = 'AUTO';
  bool _useCustomSni = false;

  // Protocol. SoftEther-only fields (hub, client MAC) are shown when it is set
  // to [VpnProtocol.softether].
  String _protocol = VpnProtocol.sstp;

  // PPP
  String _authProtocol = 'AUTO';
  bool _ipv4Enabled = true;
  bool _ipv6Enabled = false;
  bool _requestStaticIp = false;

  // Routing
  bool _addDefaultRoute = true;
  bool _routePrivateAddresses = false;

  // App-based routing
  bool _appBasedEnabled = false;
  List<String> _selectedApps = [];

  // Reconnection
  bool _reconnectionEnabled = false;

  /// Draft used while creating a new profile (not yet in the provider list).
  late final VpnProfile _draft;

  bool get _isNew => widget.profileId == null;

  @override
  void initState() {
    super.initState();
    _draft = VpnProfile(id: context.read<VpnProvider>().newProfileId());
    _loadSettings();
  }

  VpnProfile get _profile {
    if (_isNew) return _draft;
    final provider = context.read<VpnProvider>();
    return provider.profiles.firstWhere(
      (p) => p.id == widget.profileId,
      orElse: () => provider.activeProfile,
    );
  }

  void _loadSettings() {
    final profile = _profile;
    _nameController.text = profile.name;
    _selectedColorIndex = profile.colorIndex;
    _protocol = profile.protocol;
    _hubController.text = profile.hubName;
    _clientMacController.text = profile.clientMac;
    _hostController.text = profile.host;
    _portController.text = profile.port.toString();
    _usernameController.text = profile.username;
    _passwordController.text = profile.password;
    _dnsController.text = profile.dns;
    _dnsEnabled = profile.dnsEnabled;
    _requestDns = profile.requestDns;
    _proxyHostController.text = profile.proxyHost;
    _proxyPortController.text = profile.proxyPort.toString();
    _proxyEnabled = profile.proxyEnabled;
    _verifyHostName = profile.verifyHostName;
    _verifySSLCert = profile.verifySSLCert;
    _sslVersion = profile.sslVersion;
    _useCustomSni = profile.useCustomSni;
    _sniController.text = profile.customSni;

    _mtuController.text = profile.pppMtu.toString();
    _mruController.text = profile.pppMru.toString();
    _authProtocol = profile.authProtocol;
    _authTimeoutController.text = profile.authTimeout.toString();
    _ipv4Enabled = profile.ipv4Enabled;
    _ipv6Enabled = profile.ipv6Enabled;
    _requestStaticIp = profile.requestStaticIp;
    _staticIpController.text = profile.staticIp;
    _addDefaultRoute = profile.addDefaultRoute;
    _routePrivateAddresses = profile.routePrivateAddresses;
    _appBasedEnabled = profile.appBasedEnabled;
    _selectedApps = List<String>.from(profile.allowedApps);
    _reconnectionEnabled = profile.reconnectionEnabled;
    _reconnectionCountController.text = profile.reconnectionCount.toString();
    _reconnectionIntervalController.text = profile.reconnectionInterval
        .toString();

    _seTcpConnectionsController.text = profile.seTcpConnections.toString();
    _seIntervalController.text = profile.seEstablishIntervalMs.toString();
    _seEncrypt = profile.seEncrypt;
    _seDisableUdpAcceleration = profile.seDisableUdpAcceleration;
    _seDisableQos = profile.seDisableQos;
    _seAuthMethod = profile.seAuthMethod;
  }

  @override
  void dispose() {
    _nameController.dispose();
    _hostController.dispose();
    _portController.dispose();
    _usernameController.dispose();
    _passwordController.dispose();
    _dnsController.dispose();
    _proxyHostController.dispose();
    _proxyPortController.dispose();
    _sniController.dispose();
    _mtuController.dispose();
    _mruController.dispose();
    _authTimeoutController.dispose();
    _staticIpController.dispose();
    _reconnectionCountController.dispose();
    _reconnectionIntervalController.dispose();
    _hubController.dispose();
    _clientMacController.dispose();
    _seTcpConnectionsController.dispose();
    _seIntervalController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: Theme.of(context).scaffoldBackgroundColor,
      appBar: AppBar(
        leading: IconButton(
          icon: const Icon(Icons.arrow_back),
          onPressed: () => Navigator.pop(context),
        ),
        title: Text(_isNew ? 'New profile' : 'Edit profile'),
        actions: [
          IconButton(
            tooltip: 'Help',
            icon: const Icon(Icons.help_outline),
            onPressed: _showHelpDialog,
          ),
          TextButton(
            onPressed: _saveSettings,
            child: Text(
              'Save',
              style: TextStyle(
                color: AppTheme.primaryColor,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ],
      ),
      body: SingleChildScrollView(
        padding: const EdgeInsets.all(20),
        child: Form(
          key: _formKey,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _buildSectionTitle('Profile'),
              const SizedBox(height: 16),
              _buildProfileSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Server Configuration'),
              const SizedBox(height: 16),
              _buildServerSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('DNS Settings'),
              const SizedBox(height: 16),
              _buildDnsSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Security'),
              const SizedBox(height: 16),
              _buildSecuritySection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Tunnel'),
              const SizedBox(height: 16),
              _buildTunnelSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Protocol Options'),
              const SizedBox(height: 16),
              _buildProtocolOptionsSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Routing'),
              const SizedBox(height: 16),
              _buildRoutingSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('App Routing'),
              const SizedBox(height: 16),
              _buildAppRoutingSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Reconnection'),
              const SizedBox(height: 16),
              _buildReconnectionSection(),
              const SizedBox(height: 32),
              _buildSectionTitle('Certificate'),
              const SizedBox(height: 16),
              _buildCertificateSection(),
              const SizedBox(height: 40),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildProfileSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          TextFormField(
            controller: _nameController,
            style: TextStyle(color: AppTheme.textPrimary),
            decoration: InputDecoration(
              labelText: 'Profile name',
              hintText: 'Defaults to the server host',
              prefixIcon: Icon(
                Icons.badge_outlined,
                color: AppTheme.textSecondary,
              ),
            ),
          ),
          const SizedBox(height: 20),
          Text(
            'Icon colour',
            style: TextStyle(fontSize: 14, color: AppTheme.textSecondary),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 12,
            runSpacing: 12,
            children: List.generate(profileColors.length, (index) {
              final selected = index == _selectedColorIndex;
              return GestureDetector(
                onTap: () => setState(() => _selectedColorIndex = index),
                child: Container(
                  width: 36,
                  height: 36,
                  decoration: BoxDecoration(
                    color: profileColors[index],
                    shape: BoxShape.circle,
                    border: Border.all(
                      color: selected
                          ? AppTheme.textPrimary
                          : Colors.transparent,
                      width: 3,
                    ),
                  ),
                  child: selected
                      ? const Icon(Icons.check, size: 18, color: Colors.white)
                      : null,
                ),
              );
            }),
          ),
        ],
      ),
    );
  }

  Widget _buildSectionTitle(String title) {
    return Text(
      title,
      style: TextStyle(
        fontSize: 14,
        fontWeight: FontWeight.w600,
        color: AppTheme.textSecondary,
        letterSpacing: 0.5,
      ),
    );
  }

  Widget _buildServerSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          Row(
            children: [
              Icon(Icons.vpn_lock_outlined, color: AppTheme.primaryColor),
              const SizedBox(width: 12),
              Expanded(
                child: Text(
                  'Protocol',
                  style: TextStyle(
                    fontSize: 16,
                    fontWeight: FontWeight.w500,
                    color: AppTheme.textPrimary,
                  ),
                ),
              ),
              _helpIcon(
                'Protocol',
                'SSTP connects with Microsoft SSTP over TLS. SoftEther '
                    "connects to the server's SSL-VPN (TCP) endpoint and joins "
                    'the SoftEther virtual hub.',
              ),
              DropdownButton<String>(
                value: _protocol,
                dropdownColor: AppTheme.cardColor,
                style: TextStyle(color: AppTheme.textPrimary),
                underline: const SizedBox(),
                items: const [
                  DropdownMenuItem(
                    value: VpnProtocol.sstp,
                    child: Text('SSTP'),
                  ),
                  DropdownMenuItem(
                    value: VpnProtocol.softether,
                    child: Text('SoftEther'),
                  ),
                ],
                onChanged: (value) {
                  if (value == null || value == _protocol) return;
                  setState(() {
                    _protocol = value;
                    // Switching protocol must not wipe anything: every field
                    // keeps its own controller, so the common ones carry over
                    // unchanged. Seed the hub default only when it is still
                    // empty (public VPN Gate servers use "VPNGATE", hand-made
                    // profiles the server default "DEFAULT").
                    if (value == VpnProtocol.softether &&
                        _hubController.text.trim().isEmpty) {
                      _hubController.text = _profile.isPublic
                          ? 'VPNGATE'
                          : 'DEFAULT';
                    }
                  });
                },
              ),
            ],
          ),
          if (_protocol == VpnProtocol.softether)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                "Connects to the server's SSL-VPN (TCP) endpoint and joins the "
                'SoftEther virtual hub. PPP and proxy options are not used by '
                'SoftEther.',
                style: TextStyle(fontSize: 11, color: AppTheme.textSecondary),
              ),
            ),
          const SizedBox(height: 16),
          TextFormField(
            controller: _hostController,
            style: TextStyle(color: AppTheme.textPrimary),
            decoration: InputDecoration(
              labelText: 'Host',
              hintText: 'vpn.example.com',
              prefixIcon: Icon(
                Icons.dns_outlined,
                color: AppTheme.textSecondary,
              ),
            ),
            validator: (value) {
              if (value == null || value.isEmpty) {
                return 'Please enter host';
              }
              return null;
            },
          ),
          const SizedBox(height: 16),
          TextFormField(
            controller: _portController,
            style: TextStyle(color: AppTheme.textPrimary),
            keyboardType: TextInputType.number,
            decoration: InputDecoration(
              labelText: 'Port',
              hintText: '443',
              prefixIcon: Icon(
                Icons.numbers_outlined,
                color: AppTheme.textSecondary,
              ),
            ),
            validator: (value) {
              if (value == null || value.isEmpty) {
                return 'Please enter port';
              }
              if (int.tryParse(value) == null) {
                return 'Please enter valid port';
              }
              return null;
            },
          ),
          const SizedBox(height: 16),
          TextFormField(
            controller: _usernameController,
            style: TextStyle(color: AppTheme.textPrimary),
            decoration: InputDecoration(
              labelText: 'Username',
              hintText: 'Enter username',
              prefixIcon: Icon(
                Icons.person_outline,
                color: AppTheme.textSecondary,
              ),
            ),
            validator: (value) {
              if (value == null || value.isEmpty) {
                return 'Please enter username';
              }
              return null;
            },
          ),
          const SizedBox(height: 16),
          TextFormField(
            controller: _passwordController,
            style: TextStyle(color: AppTheme.textPrimary),
            obscureText: _obscurePassword,
            decoration: InputDecoration(
              labelText: 'Password',
              hintText: 'Enter password',
              prefixIcon: Icon(
                Icons.lock_outline,
                color: AppTheme.textSecondary,
              ),
              suffixIcon: IconButton(
                icon: Icon(
                  _obscurePassword
                      ? Icons.visibility_outlined
                      : Icons.visibility_off_outlined,
                  color: AppTheme.textSecondary,
                ),
                onPressed: () {
                  setState(() {
                    _obscurePassword = !_obscurePassword;
                  });
                },
              ),
            ),
            validator: (value) {
              if (value == null || value.isEmpty) {
                return 'Please enter password';
              }
              return null;
            },
          ),
          if (_protocol == VpnProtocol.softether) ...[
            const SizedBox(height: 16),
            TextFormField(
              key: const ValueKey('softether_hub'),
              controller: _hubController,
              style: TextStyle(color: AppTheme.textPrimary),
              decoration: InputDecoration(
                labelText: 'Virtual hub',
                hintText: 'DEFAULT',
                prefixIcon: Icon(
                  Icons.hub_outlined,
                  color: AppTheme.textSecondary,
                ),
              ),
              validator: (value) {
                if (value == null || value.trim().isEmpty) {
                  return 'Please enter the hub name';
                }
                return null;
              },
            ),
            const SizedBox(height: 16),
            TextFormField(
              key: const ValueKey('softether_client_mac'),
              controller: _clientMacController,
              style: TextStyle(color: AppTheme.textPrimary),
              decoration: InputDecoration(
                labelText: 'Client MAC (optional)',
                hintText: 'AA:BB:CC:DD:EE:FF',
                prefixIcon: Icon(
                  Icons.badge_outlined,
                  color: AppTheme.textSecondary,
                ),
              ),
              validator: (value) {
                final mac = (value ?? '').trim();
                if (mac.isEmpty) return null;
                if (!_isValidMac(mac)) {
                  return 'Use 6 hex bytes, e.g. AA:BB:CC:DD:EE:FF';
                }
                return null;
              },
            ),
          ],
        ],
      ),
    );
  }

  /// Accepts "AA:BB:CC:DD:EE:FF", "AA-BB-..." or "AABBCCDDEEFF".
  static final RegExp _macRe = RegExp(
    r'^([0-9A-Fa-f]{2}[:\-]?){5}[0-9A-Fa-f]{2}$',
  );

  bool _isValidMac(String value) => _macRe.hasMatch(value);

  Widget _buildDnsSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Row(
                children: [
                  Icon(Icons.dns, color: AppTheme.primaryColor),
                  SizedBox(width: 12),
                  Text(
                    'Custom DNS',
                    style: TextStyle(
                      fontSize: 16,
                      fontWeight: FontWeight.w500,
                      color: AppTheme.textPrimary,
                    ),
                  ),
                  _helpIcon(
                    'Custom DNS',
                    'Use the DNS server entered below instead of the default '
                        'resolver. When "Request DNS from server" is on, this '
                        'address is used in addition to the DNS servers pushed '
                        'by the VPN server.',
                  ),
                ],
              ),
              Switch(
                value: _dnsEnabled,
                onChanged: (value) {
                  setState(() {
                    _dnsEnabled = value;
                  });
                },
              ),
            ],
          ),
          if (_dnsEnabled) ...[
            const SizedBox(height: 16),
            TextFormField(
              controller: _dnsController,
              style: TextStyle(color: AppTheme.textPrimary),
              decoration: InputDecoration(
                labelText: 'DNS Server',
                hintText: '8.8.8.8',
                prefixIcon: Icon(
                  Icons.public_outlined,
                  color: AppTheme.textSecondary,
                ),
              ),
            ),
          ],
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildSwitchTile(
            icon: Icons.dns_outlined,
            title: 'Request DNS from server',
            subtitle: 'Use DNS servers pushed by the VPN server',
            value: _requestDns,
            help:
                'Ask the VPN server for its DNS servers. When off, only the '
                'Custom DNS above is used.',
            onChanged: (value) {
              setState(() {
                _requestDns = value;
              });
            },
          ),
        ],
      ),
    );
  }

  Widget _buildSecuritySection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          _buildSwitchTile(
            icon: Icons.verified_user_outlined,
            title: 'Verify SSL Certificate',
            subtitle: 'Validate the server certificate',
            value: _verifySSLCert,
            help:
                "Checks that the server certificate is trusted: its signature "
                "chain leads to a CA in Android's system store (or a "
                'certificate imported under Add Certificate) and it is not '
                'expired. It does not check which host the certificate was '
                'issued for — that is what Verify Hostname does. Both checks '
                'together give full TLS verification.\n\n'
                'Off by default because many public VPN Gate and self-hosted '
                'servers use self-signed or otherwise untrusted certificates, '
                'so turning this on would block connections to them.',
            onChanged: (value) {
              setState(() {
                _verifySSLCert = value;
              });
            },
          ),
          if (_verifySSLCert)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Icon(
                    Icons.warning_amber_rounded,
                    size: 16,
                    color: Colors.orange,
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      'Strict verification is on. Connections to servers with '
                      'self-signed or otherwise untrusted certificates '
                      '(common among public VPN Gate and self-hosted servers) '
                      'will fail.',
                      style: TextStyle(
                        fontSize: 11,
                        color: Colors.orange,
                        height: 1.3,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildSwitchTile(
            icon: Icons.fact_check_outlined,
            title: 'Verify Hostname',
            subtitle:
                'Validate that the certificate matches the server hostname',
            value: _verifyHostName,
            help:
                'Checks that the server certificate was issued for the '
                'hostname or IP address you connect to (its CN/SAN fields). '
                'It does not check whether the certificate is signed by a '
                'trusted CA — that is what Verify SSL Certificate does. Both '
                'checks together give full TLS verification.\n\n'
                'Off by default: many public VPN Gate and self-hosted servers '
                'list only a DNS name in their certificate, so connecting by '
                'IP address, or a server with a mismatched self-signed '
                'certificate, would be rejected. Turn it off if you connect '
                'by IP to a server whose certificate only lists its DNS name.',
            onChanged: (value) {
              setState(() {
                _verifyHostName = value;
              });
            },
          ),
          Divider(color: AppTheme.dividerColor, height: 24),
          Row(
            children: [
              Icon(Icons.lock_clock_outlined, color: AppTheme.primaryColor),
              const SizedBox(width: 12),
              Expanded(
                child: Text(
                  'SSL Version',
                  style: TextStyle(
                    fontSize: 16,
                    fontWeight: FontWeight.w500,
                    color: AppTheme.textPrimary,
                  ),
                ),
              ),
              _helpIcon(
                'SSL Version',
                'Pin a TLS version. Auto negotiates the highest version the '
                    'server accepts (TLS 1.3 down to 1.0).',
              ),
              DropdownButton<String>(
                value: _sslVersion,
                dropdownColor: AppTheme.cardColor,
                style: TextStyle(color: AppTheme.textPrimary),
                underline: const SizedBox(),
                items: const [
                  DropdownMenuItem(
                    value: 'AUTO',
                    child: Text('Auto', style: TextStyle(fontSize: 14)),
                  ),
                  DropdownMenuItem(value: 'TLSv1', child: Text('TLS 1.0')),
                  DropdownMenuItem(value: 'TLSv1_1', child: Text('TLS 1.1')),
                  DropdownMenuItem(value: 'TLSv1_2', child: Text('TLS 1.2')),
                  DropdownMenuItem(value: 'TLSv1_3', child: Text('TLS 1.3')),
                ],
                onChanged: (value) {
                  if (value != null) {
                    setState(() {
                      _sslVersion = value;
                    });
                  }
                },
              ),
            ],
          ),
          if (_sslVersion == 'AUTO')
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                'Tries TLS 1.3 first, then falls back to 1.2, 1.1 and 1.0.',
                style: TextStyle(fontSize: 11, color: AppTheme.textSecondary),
              ),
            ),
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildSwitchTile(
            icon: Icons.dns_outlined,
            title: 'Custom SNI',
            subtitle: 'Override the TLS server name (SNI)',
            value: _useCustomSni,
            help:
                'Send a different TLS server name (SNI) during the handshake, '
                'for servers behind a reverse proxy or CDN that route TLS by '
                'SNI. Verify Hostname, when enabled, still checks the actual '
                'connect hostname, not this value.',
            onChanged: (value) {
              setState(() {
                _useCustomSni = value;
              });
            },
          ),
          if (_useCustomSni) ...[
            const SizedBox(height: 16),
            TextFormField(
              controller: _sniController,
              style: TextStyle(color: AppTheme.textPrimary),
              decoration: InputDecoration(
                labelText: 'SNI Hostname',
                hintText: 'example.com',
                prefixIcon: Icon(
                  Icons.dns_outlined,
                  color: AppTheme.textSecondary,
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildTunnelSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          Row(
            children: [
              Expanded(
                child: TextFormField(
                  controller: _mtuController,
                  style: TextStyle(color: AppTheme.textPrimary),
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(
                    labelText: 'MTU',
                    hintText: '1500',
                  ),
                ),
              ),
              _helpIcon(
                'MTU',
                'Tunnel MTU. Lower it if large packets are dropped '
                    '(e.g. 1400).',
              ),
              if (_protocol == VpnProtocol.sstp) ...[
                const SizedBox(width: 16),
                Expanded(
                  child: TextFormField(
                    controller: _mruController,
                    style: TextStyle(color: AppTheme.textPrimary),
                    keyboardType: TextInputType.number,
                    decoration: const InputDecoration(
                      labelText: 'MRU',
                      hintText: '1500',
                    ),
                  ),
                ),
              ],
            ],
          ),
          if (_protocol == VpnProtocol.sstp) ...[
            Divider(color: AppTheme.dividerColor, height: 24),
            _buildSwitchTile(
              icon: Icons.language_outlined,
              title: 'IPv4',
              subtitle: 'Enable IPv4 over PPP',
              value: _ipv4Enabled,
              onChanged: (value) {
                setState(() {
                  _ipv4Enabled = value;
                });
              },
            ),
            Divider(color: AppTheme.dividerColor, height: 24),
            _buildSwitchTile(
              icon: Icons.language_outlined,
              title: 'IPv6',
              subtitle: 'Enable IPv6 over PPP',
              value: _ipv6Enabled,
              onChanged: (value) {
                setState(() {
                  _ipv6Enabled = value;
                });
              },
            ),
            Divider(color: AppTheme.dividerColor, height: 24),
            _buildSwitchTile(
              icon: Icons.pin_outlined,
              title: 'Static IPv4 address',
              subtitle: 'Request a fixed address instead of DHCP',
              value: _requestStaticIp,
              onChanged: (value) {
                setState(() {
                  _requestStaticIp = value;
                });
              },
            ),
            if (_requestStaticIp) ...[
              const SizedBox(height: 16),
              TextFormField(
                controller: _staticIpController,
                style: TextStyle(color: AppTheme.textPrimary),
                keyboardType: TextInputType.number,
                decoration: InputDecoration(
                  labelText: 'IPv4 address',
                  hintText: '10.8.0.4',
                  prefixIcon: Icon(
                    Icons.pin_outlined,
                    color: AppTheme.textSecondary,
                  ),
                ),
              ),
            ],
          ] else ...[
            Divider(color: AppTheme.dividerColor, height: 24),
            _buildSwitchTile(
              icon: Icons.language_outlined,
              title: 'IPv6',
              subtitle: 'Enable IPv6 on the tunnel',
              value: _ipv6Enabled,
              help:
                  'Adds an IPv6 ULA address, DNS and default route to the '
                  'tunnel.',
              onChanged: (value) {
                setState(() {
                  _ipv6Enabled = value;
                });
              },
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildProtocolOptionsSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: _protocol == VpnProtocol.sstp
            ? _buildSstpOptions()
            : _buildSoftetherOptions(),
      ),
    );
  }

  /// SSTP-only options: proxy and PPP authentication.
  List<Widget> _buildSstpOptions() {
    return [
      Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Row(
            children: [
              Icon(Icons.security, color: AppTheme.primaryColor),
              SizedBox(width: 12),
              Text(
                'Proxy',
                style: TextStyle(
                  fontSize: 16,
                  fontWeight: FontWeight.w500,
                  color: AppTheme.textPrimary,
                ),
              ),
            ],
          ),
          Switch(
            value: _proxyEnabled,
            onChanged: (value) {
              setState(() {
                _proxyEnabled = value;
              });
            },
          ),
        ],
      ),
      if (_proxyEnabled) ...[
        const SizedBox(height: 16),
        TextFormField(
          controller: _proxyHostController,
          style: TextStyle(color: AppTheme.textPrimary),
          decoration: InputDecoration(
            labelText: 'Proxy Host',
            hintText: 'proxy.example.com',
            prefixIcon: Icon(
              Icons.computer_outlined,
              color: AppTheme.textSecondary,
            ),
          ),
        ),
        const SizedBox(height: 16),
        TextFormField(
          controller: _proxyPortController,
          style: TextStyle(color: AppTheme.textPrimary),
          keyboardType: TextInputType.number,
          decoration: InputDecoration(
            labelText: 'Proxy Port',
            hintText: '8080',
            prefixIcon: Icon(
              Icons.numbers_outlined,
              color: AppTheme.textSecondary,
            ),
          ),
        ),
      ],
      Divider(color: AppTheme.dividerColor, height: 32),
      Row(
        children: [
          Icon(Icons.lock_outline, color: AppTheme.primaryColor),
          const SizedBox(width: 12),
          Expanded(
            child: Text(
              'Authentication',
              style: TextStyle(
                fontSize: 16,
                fontWeight: FontWeight.w500,
                color: AppTheme.textPrimary,
              ),
            ),
          ),
          _helpIcon(
            'Authentication',
            'PPP authentication method. Auto tries MSCHAPv2 first, then '
                'PAP if the server rejects it.',
          ),
          DropdownButton<String>(
            value: _authProtocol,
            dropdownColor: AppTheme.cardColor,
            style: TextStyle(color: AppTheme.textPrimary),
            underline: const SizedBox(),
            items: const [
              DropdownMenuItem(
                value: 'AUTO',
                child: Text('Auto', style: TextStyle(fontSize: 14)),
              ),
              DropdownMenuItem(value: 'MSCHAPv2', child: Text('MSCHAPv2')),
              DropdownMenuItem(value: 'PAP', child: Text('PAP')),
            ],
            onChanged: (value) {
              if (value != null) {
                setState(() {
                  _authProtocol = value;
                });
              }
            },
          ),
        ],
      ),
      if (_authProtocol == 'AUTO')
        Padding(
          padding: const EdgeInsets.only(top: 6),
          child: Text(
            'Tries MSCHAPv2 first, then PAP if the server rejects it.',
            style: TextStyle(fontSize: 11, color: AppTheme.textSecondary),
          ),
        ),
      const SizedBox(height: 16),
      TextFormField(
        controller: _authTimeoutController,
        style: TextStyle(color: AppTheme.textPrimary),
        keyboardType: TextInputType.number,
        decoration: InputDecoration(
          labelText: 'Authentication timeout (s)',
          hintText: '5',
          prefixIcon: Icon(Icons.timer_outlined, color: AppTheme.textSecondary),
        ),
      ),
    ];
  }

  /// SoftEther-only session and authentication options.
  List<Widget> _buildSoftetherOptions() {
    return [
      Row(
        children: [
          Expanded(
            child: TextFormField(
              key: const ValueKey('softether_tcp_connections'),
              controller: _seTcpConnectionsController,
              style: TextStyle(color: AppTheme.textPrimary),
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(
                labelText: 'Number of TCP connections (1-8)',
                hintText: '2',
              ),
              validator: (value) {
                final n = int.tryParse((value ?? '').trim());
                if (n == null || n < 1 || n > 8) {
                  return 'Enter a value between 1 and 8';
                }
                return null;
              },
            ),
          ),
          _helpIcon(
            'Number of TCP connections',
            'How many parallel TCP connections the client may open (1-8). '
                'More connections can raise throughput on fast links but '
                'cost battery. The server may allow fewer; the connection '
                'log shows how many are actually up. Default 2.',
          ),
        ],
      ),
      const SizedBox(height: 16),
      Row(
        children: [
          Expanded(
            child: TextFormField(
              key: const ValueKey('softether_establish_interval'),
              controller: _seIntervalController,
              style: TextStyle(color: AppTheme.textPrimary),
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(
                labelText: 'Establishing interval (ms)',
                hintText: '1000',
              ),
            ),
          ),
          _helpIcon(
            'Establishing interval',
            'Milliseconds to wait between opening additional connections, '
                'so they are not established all at once. Default 1000 ms.',
          ),
        ],
      ),
      Divider(color: AppTheme.dividerColor, height: 24),
      _buildSwitchTile(
        icon: Icons.enhanced_encryption_outlined,
        title: 'Encrypt VPN Session with SSL',
        subtitle: 'Encrypt the session data channel',
        value: _seEncrypt,
        help:
            'On: the data channel runs inside TLS. Off: the login handshake '
            'still runs over TLS, but the tunnel data is sent unencrypted '
            'on the raw TCP connection, exactly like the Windows client. '
            'The negotiated state is shown in the connection log.',
        onChanged: (value) {
          setState(() {
            _seEncrypt = value;
          });
        },
      ),
      Divider(color: AppTheme.dividerColor, height: 24),
      _buildSwitchTile(
        icon: Icons.speed_outlined,
        title: 'Disable UDP Acceleration',
        subtitle: 'Connect over TCP only',
        value: _seDisableUdpAcceleration,
        help:
            'On by default: this client connects over TCP. Turn it off '
            'to let the client try SoftEther UDP acceleration when the '
            'server advertises a UDP port.',
        onChanged: (value) {
          setState(() {
            _seDisableUdpAcceleration = value;
          });
        },
      ),
      Divider(color: AppTheme.dividerColor, height: 24),
      _buildSwitchTile(
        icon: Icons.phone_in_talk_outlined,
        title: 'Disable VoIP / QoS Functions',
        subtitle: 'Turn off SoftEther VoIP/QoS handling',
        value: _seDisableQos,
        help:
            'Off by default (QoS enabled). Turn it on to disable the '
            'SoftEther VoIP/QoS functions.',
        onChanged: (value) {
          setState(() {
            _seDisableQos = value;
          });
        },
      ),
      Divider(color: AppTheme.dividerColor, height: 24),
      Row(
        children: [
          Icon(Icons.key_outlined, color: AppTheme.primaryColor),
          const SizedBox(width: 12),
          Expanded(
            child: Text(
              'Authentication method',
              style: TextStyle(
                fontSize: 16,
                fontWeight: FontWeight.w500,
                color: AppTheme.textPrimary,
              ),
            ),
          ),
          _helpIcon(
            'Authentication method',
            'SoftEther authentication method. Auto uses the hashed password '
                'when a username is set, otherwise anonymous. Plain password '
                'is for RADIUS servers.',
          ),
          DropdownButton<String>(
            value: _seAuthMethod,
            dropdownColor: AppTheme.cardColor,
            style: TextStyle(color: AppTheme.textPrimary),
            underline: const SizedBox(),
            items: const [
              DropdownMenuItem(
                value: 'AUTO',
                child: Text('Auto', style: TextStyle(fontSize: 14)),
              ),
              DropdownMenuItem(
                value: 'ANONYMOUS',
                child: Text('Anonymous', style: TextStyle(fontSize: 14)),
              ),
              DropdownMenuItem(
                value: 'PASSWORD',
                child: Text('Password', style: TextStyle(fontSize: 14)),
              ),
              DropdownMenuItem(
                value: 'PLAIN_PASSWORD',
                child: Text('Plain password', style: TextStyle(fontSize: 14)),
              ),
            ],
            onChanged: (value) {
              if (value != null) {
                setState(() {
                  _seAuthMethod = value;
                });
              }
            },
          ),
        ],
      ),
    ];
  }

  Widget _buildRoutingSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          _buildSwitchTile(
            icon: Icons.route_outlined,
            title: 'Default route',
            subtitle: 'Route all traffic through the VPN',
            value: _addDefaultRoute,
            onChanged: (value) {
              setState(() {
                _addDefaultRoute = value;
              });
            },
          ),
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildSwitchTile(
            icon: Icons.lan_outlined,
            title: 'Route private addresses',
            subtitle: 'Route 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16',
            value: _routePrivateAddresses,
            onChanged: (value) {
              setState(() {
                _routePrivateAddresses = value;
              });
            },
          ),
        ],
      ),
    );
  }

  Widget _buildAppRoutingSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          _buildSwitchTile(
            icon: Icons.apps_outlined,
            title: 'Route only selected apps',
            subtitle: 'Only the chosen apps use the VPN tunnel',
            value: _appBasedEnabled,
            onChanged: (value) {
              setState(() {
                _appBasedEnabled = value;
              });
            },
          ),
          Divider(color: AppTheme.dividerColor, height: 24),
          InkWell(
            onTap: _openAppPicker,
            borderRadius: BorderRadius.circular(12),
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 8),
              child: Row(
                children: [
                  Icon(Icons.checklist_outlined, color: AppTheme.primaryColor),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Select applications',
                          style: TextStyle(
                            fontSize: 16,
                            fontWeight: FontWeight.w500,
                            color: AppTheme.textPrimary,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          _selectedApps.isEmpty
                              ? 'No apps selected'
                              : '${_selectedApps.length} app(s) selected',
                          style: TextStyle(
                            fontSize: 12,
                            color: AppTheme.textSecondary,
                          ),
                        ),
                      ],
                    ),
                  ),
                  Icon(Icons.chevron_right, color: AppTheme.textSecondary),
                ],
              ),
            ),
          ),
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildAppRoutingAction(
            icon: Icons.bookmark_add_outlined,
            title: 'Save selected apps',
            subtitle: _selectedApps.isEmpty
                ? 'Nothing to save yet'
                : 'Store this list to reuse in other profiles',
            enabled: _selectedApps.isNotEmpty,
            onTap: _saveAppPreset,
          ),
          Divider(color: AppTheme.dividerColor, height: 24),
          _buildAppRoutingAction(
            icon: Icons.bookmarks_outlined,
            title: 'Load saved list',
            subtitle: context.watch<VpnProvider>().appPresets.isEmpty
                ? 'No saved lists yet'
                : '${context.watch<VpnProvider>().appPresets.length} saved '
                      'list(s) available',
            enabled: context.watch<VpnProvider>().appPresets.isNotEmpty,
            onTap: _loadAppPreset,
          ),
        ],
      ),
    );
  }

  Widget _buildAppRoutingAction({
    required IconData icon,
    required String title,
    required String subtitle,
    required bool enabled,
    required VoidCallback onTap,
  }) {
    final color = enabled ? AppTheme.primaryColor : AppTheme.textSecondary;
    return InkWell(
      onTap: enabled ? onTap : null,
      borderRadius: BorderRadius.circular(12),
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 8),
        child: Row(
          children: [
            Icon(icon, color: color),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: TextStyle(
                      fontSize: 16,
                      fontWeight: FontWeight.w500,
                      color: enabled ? AppTheme.textPrimary : color,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    style: TextStyle(
                      fontSize: 12,
                      color: AppTheme.textSecondary,
                    ),
                  ),
                ],
              ),
            ),
            Icon(Icons.chevron_right, color: color),
          ],
        ),
      ),
    );
  }

  /// Asks for a name and stores the current selection as a reusable preset.
  Future<void> _saveAppPreset() async {
    if (_selectedApps.isEmpty) return;
    final controller = TextEditingController();
    final name = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        backgroundColor: AppTheme.cardColor,
        title: Text(
          'Save app list',
          style: TextStyle(color: AppTheme.textPrimary),
        ),
        content: TextField(
          controller: controller,
          autofocus: true,
          style: TextStyle(color: AppTheme.textPrimary),
          decoration: const InputDecoration(
            labelText: 'List name',
            hintText: 'e.g. Browsers',
          ),
          onSubmitted: (value) => Navigator.pop(dialogContext, value),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('Cancel'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, controller.text),
            child: const Text('Save'),
          ),
        ],
      ),
    );
    controller.dispose();
    if (name == null || name.trim().isEmpty || !mounted) return;

    await context.read<VpnProvider>().saveAppPreset(
      name,
      List<String>.from(_selectedApps),
    );
    if (!mounted) return;
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(SnackBar(content: Text('Saved "${name.trim()}"')));
  }

  /// Shows the saved lists and applies the chosen one to the current profile.
  Future<void> _loadAppPreset() async {
    final provider = context.read<VpnProvider>();
    final presets = provider.appPresets;
    if (presets.isEmpty) return;

    final selected = await showDialog<AppListPreset>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        backgroundColor: AppTheme.cardColor,
        title: Text(
          'Load app list',
          style: TextStyle(color: AppTheme.textPrimary),
        ),
        contentPadding: const EdgeInsets.symmetric(vertical: 12),
        content: SizedBox(
          width: double.maxFinite,
          child: ListView.builder(
            shrinkWrap: true,
            itemCount: presets.length,
            itemBuilder: (context, index) {
              final preset = presets[index];
              return ListTile(
                leading: Icon(
                  Icons.bookmarks_outlined,
                  color: AppTheme.primaryColor,
                ),
                title: Text(
                  preset.name,
                  style: TextStyle(color: AppTheme.textPrimary),
                ),
                subtitle: Text(
                  '${preset.packages.length} app(s)',
                  style: TextStyle(fontSize: 12, color: AppTheme.textSecondary),
                ),
                trailing: IconButton(
                  icon: Icon(
                    Icons.delete_outline,
                    color: AppTheme.textSecondary,
                  ),
                  tooltip: 'Delete',
                  onPressed: () async {
                    await provider.deleteAppPreset(preset.id);
                    if (dialogContext.mounted) Navigator.pop(dialogContext);
                  },
                ),
                onTap: () => Navigator.pop(dialogContext, preset),
              );
            },
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('Cancel'),
          ),
        ],
      ),
    );

    if (selected == null || !mounted) return;
    setState(() {
      _selectedApps = List<String>.from(selected.packages);
    });
  }

  Future<void> _openAppPicker() async {
    final result = await Navigator.push<List<String>>(
      context,
      MaterialPageRoute(
        builder: (context) => AppsScreen(initiallySelected: _selectedApps),
      ),
    );
    if (result != null && mounted) {
      setState(() {
        _selectedApps = result;
      });
    }
  }

  Widget _buildReconnectionSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Column(
        children: [
          _buildSwitchTile(
            icon: Icons.refresh_outlined,
            title: 'Auto reconnection',
            subtitle: 'Reconnect automatically when the tunnel drops',
            value: _reconnectionEnabled,
            onChanged: (value) {
              setState(() {
                _reconnectionEnabled = value;
              });
            },
          ),
          if (_reconnectionEnabled) ...[
            const SizedBox(height: 16),
            Row(
              children: [
                Expanded(
                  child: TextFormField(
                    controller: _reconnectionCountController,
                    style: TextStyle(color: AppTheme.textPrimary),
                    keyboardType: TextInputType.number,
                    decoration: const InputDecoration(
                      labelText: 'Retry count',
                      hintText: '3',
                    ),
                  ),
                ),
                const SizedBox(width: 16),
                Expanded(
                  child: TextFormField(
                    controller: _reconnectionIntervalController,
                    style: TextStyle(color: AppTheme.textPrimary),
                    keyboardType: TextInputType.number,
                    decoration: const InputDecoration(
                      labelText: 'Retry interval (s)',
                      hintText: '10',
                    ),
                  ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildSwitchTile({
    required IconData icon,
    required String title,
    required String subtitle,
    required bool value,
    required ValueChanged<bool> onChanged,
    String? help,
  }) {
    return Row(
      children: [
        Icon(icon, color: AppTheme.primaryColor),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Flexible(
                    child: Text(
                      title,
                      style: TextStyle(
                        fontSize: 16,
                        fontWeight: FontWeight.w500,
                        color: AppTheme.textPrimary,
                      ),
                    ),
                  ),
                  if (help != null) _helpIcon(title, help),
                ],
              ),
              const SizedBox(height: 2),
              Text(
                subtitle,
                style: TextStyle(fontSize: 12, color: AppTheme.textSecondary),
              ),
            ],
          ),
        ),
        Switch(value: value, onChanged: onChanged),
      ],
    );
  }

  /// A small "?" button that opens a dialog with a short description.
  Widget _helpIcon(String title, String body) {
    return IconButton(
      iconSize: 16,
      visualDensity: VisualDensity.compact,
      padding: EdgeInsets.zero,
      constraints: const BoxConstraints(minWidth: 24, minHeight: 24),
      tooltip: 'About "$title"',
      icon: Icon(Icons.help_outline, color: AppTheme.textSecondary),
      onPressed: () => _showOptionHelp(title, body),
    );
  }

  void _showOptionHelp(String title, String body) {
    showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        backgroundColor: AppTheme.cardColor,
        title: Text(title, style: TextStyle(color: AppTheme.textPrimary)),
        content: SingleChildScrollView(
          child: Text(
            body,
            style: TextStyle(color: AppTheme.textPrimary, height: 1.35),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('Got it'),
          ),
        ],
      ),
    );
  }

  /// A full reference of every option, grouped into common and protocol-only
  /// settings.
  void _showHelpDialog() {
    const commonHelp = <(String, String)>[
      (
        'Protocol',
        'SSTP connects with Microsoft SSTP over TLS. SoftEther connects to '
            "the server's SSL-VPN (TCP) endpoint and joins the SoftEther "
            'virtual hub.',
      ),
      (
        'Host / Port',
        'Server address and TCP port. VPN Gate uses 443 for both protocols.',
      ),
      (
        'Username / Password',
        'Login credentials. VPN Gate public servers use vpn / vpn.',
      ),
      (
        'DNS Settings',
        'Custom DNS overrides the resolver. "Request DNS from server" asks the '
            'VPN server for its own DNS servers; when off, only Custom DNS is '
            'used. Both apply to SSTP and SoftEther.',
      ),
      (
        'Verify SSL Certificate',
        'Checks the certificate chain: the server certificate must be signed by '
            "a CA trusted by Android (or imported under Add Certificate) and "
            'must not be expired. It does not check the hostname in the '
            'certificate. Off by default because many public VPN Gate and '
            'self-hosted servers use self-signed certificates; turning it on '
            'blocks those servers.',
      ),
      (
        'Verify Hostname',
        'Checks that the certificate was issued for the hostname or IP you '
            'connect to (CN/SAN). It does not check the certificate chain. '
            'Together with Verify SSL Certificate it gives full TLS '
            'verification, like a browser. Off by default because public VPN '
            'Gate certificates list only a DNS name (connecting by IP would '
            'fail) and self-signed servers often have mismatched names.',
      ),
      (
        'SSL Version / Custom SNI',
        'SSL Version pins a TLS version (Auto negotiates TLS 1.3 down to '
            '1.0). Custom SNI overrides the TLS server name sent during the '
            'handshake; Verify Hostname still checks the real connect '
            'hostname. Both apply to SSTP and SoftEther.',
      ),
      (
        'Tunnel',
        'MTU is the tunnel maximum transmission unit; lower it if large '
            'packets are dropped (e.g. 1400). SSTP also has MRU. IPv6 can be '
            'enabled on both protocols; SSTP additionally offers IPv4 over PPP '
            'and Static IPv4.',
      ),
      (
        'Routing',
        'Default route sends all traffic through the VPN; "Route private '
            'addresses" adds routes for the private IPv4 ranges.',
      ),
      (
        'App Routing',
        'Allow-list: when enabled, only the selected apps use the tunnel.',
      ),
      (
        'Reconnection',
        'Reconnect automatically after a drop, with a retry count and interval.',
      ),
      (
        'Certificate',
        'Import CA certificates (PEM) used when Verify SSL Certificate is on. '
            'Works for both SSTP and SoftEther.',
      ),
    ];

    const sstpHelp = <(String, String)>[
      ('Proxy', 'Route the SSTP connection through an HTTP proxy.'),
      (
        'PPP Authentication',
        'PPP authentication method. Auto tries MSCHAPv2 first, then PAP if the '
            'server rejects it.',
      ),
      (
        'Authentication timeout',
        'Seconds to wait for the PPP authentication reply.',
      ),
      (
        'MRU',
        'Maximum receive unit of the PPP tunnel. Lower it if large packets '
            'are dropped (e.g. 1400).',
      ),
      ('IPv4', 'Enable IPv4 over PPP.'),
      ('Static IPv4', 'Request a fixed IPv4 address instead of DHCP.'),
    ];

    const softetherHelp = <(String, String)>[
      (
        'Virtual hub',
        'The SoftEther virtual hub to join. VPN Gate public servers use '
            '"VPNGATE"; a hand-made profile usually targets "DEFAULT".',
      ),
      (
        'Client MAC',
        'Optional L2 address. Leave empty to derive a stable address from the '
            'server, which avoids ARP flapping on local-bridge servers.',
      ),
      (
        'Number of TCP connections',
        'How many parallel TCP connections the client may open (1-8). More '
            'connections can raise throughput on fast links but cost battery. '
            'The server may allow fewer; the connection log shows how many are '
            'actually up. Default 2.',
      ),
      (
        'Establishing interval',
        'Milliseconds to wait between opening additional connections, so they '
            'are not established all at once. Default 1000 ms.',
      ),
      (
        'Encrypt VPN Session with SSL',
        'On: the data channel runs inside TLS. Off: the login handshake still '
            'runs over TLS, but the tunnel data is sent unencrypted on the raw '
            'TCP connection, exactly like the Windows client. The negotiated '
            'state is shown in the connection log.',
      ),
      (
        'Disable UDP Acceleration',
        'On by default: this client connects over TCP. Turn it off to let the '
            'client try SoftEther UDP acceleration when the server advertises a '
            'UDP port.',
      ),
      (
        'Disable VoIP / QoS Functions',
        'Turn off SoftEther VoIP/QoS handling. Off by default (QoS enabled).',
      ),
      (
        'Authentication method',
        'SoftEther authentication method. Auto uses the hashed password when a '
            'username is set, otherwise anonymous. Plain password is for '
            'RADIUS servers.',
      ),
    ];

    showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        backgroundColor: AppTheme.cardColor,
        title: Text(
          'Settings help',
          style: TextStyle(color: AppTheme.textPrimary),
        ),
        content: SizedBox(
          width: double.maxFinite,
          child: ListView(
            shrinkWrap: true,
            children: [
              _helpSectionHeader('Common settings'),
              ...commonHelp.map(_helpEntry),
              const SizedBox(height: 16),
              _helpSectionHeader('SSTP only'),
              ...sstpHelp.map(_helpEntry),
              const SizedBox(height: 16),
              _helpSectionHeader('SoftEther only'),
              ...softetherHelp.map(_helpEntry),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('Close'),
          ),
        ],
      ),
    );
  }

  Widget _helpSectionHeader(String title) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Text(
        title,
        style: TextStyle(
          fontSize: 14,
          fontWeight: FontWeight.w700,
          color: AppTheme.primaryColor,
          letterSpacing: 0.5,
        ),
      ),
    );
  }

  Widget _helpEntry((String, String) entry) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            entry.$1,
            style: TextStyle(
              fontSize: 14,
              fontWeight: FontWeight.w600,
              color: AppTheme.textPrimary,
            ),
          ),
          const SizedBox(height: 2),
          Text(
            entry.$2,
            style: TextStyle(
              fontSize: 12,
              color: AppTheme.textSecondary,
              height: 1.3,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildCertificateSection() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 19),
      decoration: BoxDecoration(
        color: AppTheme.cardColor,
        borderRadius: BorderRadius.circular(16),
      ),
      child: InkWell(
        onTap: () async {
          final vpnProvider = context.read<VpnProvider>();
          final certPath = await vpnProvider.addCertificate();
          if (certPath != null && mounted) {
            ScaffoldMessenger.of(context).showSnackBar(
              SnackBar(content: Text('Certificate added: $certPath')),
            );
          }
        },
        borderRadius: BorderRadius.circular(16),
        child: Row(
          children: [
            Container(
              width: 48,
              height: 48,
              decoration: BoxDecoration(
                color: AppTheme.primaryColor.withValues(alpha: 0.2),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Icon(
                Icons.add_card_outlined,
                color: AppTheme.primaryColor,
              ),
            ),
            const SizedBox(width: 16),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Add Certificate',
                    style: TextStyle(
                      fontSize: 16,
                      fontWeight: FontWeight.w600,
                      color: AppTheme.textPrimary,
                    ),
                  ),
                  SizedBox(height: 4),
                  Text(
                    'Import CA certificates (PEM) used when Verify SSL '
                    'Certificate is on. Works for both SSTP and SoftEther.',
                    style: TextStyle(
                      fontSize: 14,
                      color: AppTheme.textSecondary,
                    ),
                  ),
                ],
              ),
            ),
            Icon(Icons.chevron_right, color: AppTheme.textSecondary),
          ],
        ),
      ),
    );
  }

  void _saveSettings() async {
    if (!_formKey.currentState!.validate()) return;

    if (_appBasedEnabled && _selectedApps.isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Select at least one application for App Routing'),
        ),
      );
      return;
    }

    final vpnProvider = context.read<VpnProvider>();
    final current = _profile;

    final updated = VpnProfile(
      id: current.id,
      name: _nameController.text.trim(),
      colorIndex: _selectedColorIndex,
      isPublic: current.isPublic,
      protocol: _protocol,
      hubName: _hubController.text.trim().isEmpty
          ? (current.isPublic ? 'VPNGATE' : 'DEFAULT')
          : _hubController.text.trim(),
      clientMac: _clientMacController.text.trim(),
      host: _hostController.text.trim(),
      port: int.tryParse(_portController.text) ?? 443,
      username: _usernameController.text,
      password: _passwordController.text,
      dns: _dnsController.text,
      dnsEnabled: _dnsEnabled,
      requestDns: _requestDns,
      proxyHost: _proxyHostController.text,
      proxyPort: int.tryParse(_proxyPortController.text) ?? 8080,
      proxyEnabled: _proxyEnabled,
      pppMtu: int.tryParse(_mtuController.text) ?? 1500,
      pppMru: int.tryParse(_mruController.text) ?? 1500,
      authProtocol: _authProtocol,
      authTimeout: int.tryParse(_authTimeoutController.text) ?? 5,
      ipv4Enabled: _ipv4Enabled,
      ipv6Enabled: _ipv6Enabled,
      requestStaticIp: _requestStaticIp,
      staticIp: _staticIpController.text.trim(),
      addDefaultRoute: _addDefaultRoute,
      routePrivateAddresses: _routePrivateAddresses,
      appBasedEnabled: _appBasedEnabled,
      allowedApps: _selectedApps,
      reconnectionEnabled: _reconnectionEnabled,
      reconnectionCount: int.tryParse(_reconnectionCountController.text) ?? 3,
      reconnectionInterval:
          int.tryParse(_reconnectionIntervalController.text) ?? 10,
      verifyHostName: _verifyHostName,
      verifySSLCert: _verifySSLCert,
      sslVersion: _sslVersion,
      useCustomSni: _useCustomSni,
      customSni: _sniController.text.trim(),
      seTcpConnections: int.tryParse(_seTcpConnectionsController.text) ?? 2,
      seEstablishIntervalMs: int.tryParse(_seIntervalController.text) ?? 1000,
      seEncrypt: _seEncrypt,
      seDisableUdpAcceleration: _seDisableUdpAcceleration,
      seDisableQos: _seDisableQos,
      seAuthMethod: _seAuthMethod,
      // Keep the parsed UDP port from the public server list, if any.
      seUdpPort: current.seUdpPort,
    );

    if (_isNew) {
      await vpnProvider.addProfile(updated);
    } else {
      await vpnProvider.saveProfile(updated);
    }

    if (mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            _isNew
                ? 'Profile added successfully'
                : 'Profile saved successfully',
          ),
        ),
      );
      Navigator.pop(context);
    }
  }
}
