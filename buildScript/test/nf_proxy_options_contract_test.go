// Managed proxy option shapes against the pinned December decoder.
package option

import (
 "context"
 "testing"

 "github.com/sagernet/sing/common/json"
 "github.com/stretchr/testify/require"
)

func TestNFAppProxyOptions(t *testing.T) {
 ctx:=context.Background()
 t.Run("vmess",func(t *testing.T){
  var o VMessOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001","security":"auto","alter_id":0,"global_padding":true,"authenticated_length":true,"packet_encoding":"xudp","tls":{"enabled":true,"server_name":"example.org"}}`),&o))
  require.Equal(t,"auto",o.Security)
  require.True(t,o.GlobalPadding)
  require.True(t,o.AuthenticatedLength)
  require.Equal(t,"xudp",o.PacketEncoding)
  require.NotNil(t,o.TLS)
  require.True(t,o.TLS.Enabled)
  require.Equal(t,"example.org",o.TLS.ServerName)
 })
 t.Run("trojan",func(t *testing.T){
  var o TrojanOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":443,"password":"test-password","tls":{"enabled":true,"server_name":"example.org"},"multiplex":{"enabled":true}}`),&o))
  require.Equal(t,"test-password",o.Password)
  require.NotNil(t,o.TLS)
  require.True(t,o.TLS.Enabled)
  require.NotNil(t,o.Multiplex)
  require.True(t,o.Multiplex.Enabled)
 })
 t.Run("shadowsocks",func(t *testing.T){
  var o ShadowsocksOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":8388,"method":"2022-blake3-aes-128-gcm","password":"AAAAAAAAAAAAAAAAAAAAAA==","udp_over_tcp":true}`),&o))
  require.Equal(t,"2022-blake3-aes-128-gcm",o.Method)
  require.NotNil(t,o.UDPOverTCP)
  require.True(t,o.UDPOverTCP.Enabled)
  var plugin ShadowsocksOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":8388,"method":"aes-128-gcm","password":"test-password","plugin":"obfs-local","plugin_opts":"obfs=http;obfs-host=example.org"}`),&plugin))
  require.Equal(t,"obfs-local",plugin.Plugin)
  require.Equal(t,"obfs=http;obfs-host=example.org",plugin.PluginOptions)
  var plain ShadowsocksOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":8388,"method":"none"}`),&plain))
  require.Empty(t,plain.Password)
 })
}

func TestNFAppQuicOptions(t *testing.T) {
 ctx:=context.Background()
 t.Run("hysteria1",func(t *testing.T){
  var o HysteriaOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":443,"auth_str":"test","up_mbps":20,"down_mbps":100,"stream_receive_window":"15728640 B","connection_receive_window":"67108864 B","disable_path_mtu_discovery":true,"tls":{"enabled":true}}`),&o))
  require.EqualValues(t,15728640,o.StreamReceiveWindow.Value())
  require.EqualValues(t,67108864,o.ConnectionReceiveWindow.Value())
  require.True(t,o.DisablePathMTUDiscovery)
 })
 t.Run("hysteria2",func(t *testing.T){
  var o Hysteria2OutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_ports":["443:445"],"hop_interval":"30s","hop_interval_max":"60s","password":"test","obfs":{"type":"gecko","password":"test","min_packet_size":100,"max_packet_size":1000},"bbr_profile":"conservative","disable_chrome_parrot":true,"tls":{"enabled":true,"alpn":["h3"]}}`),&o))
  require.NotNil(t,o.Obfs)
  require.Equal(t,"gecko",o.Obfs.Type)
  require.Equal(t,100,o.Obfs.GeckoOptions.MinPacketSize)
  require.Equal(t,1000,o.Obfs.GeckoOptions.MaxPacketSize)
  require.Equal(t,"conservative",o.BBRProfile)
  require.True(t,o.DisableChromeParrot)
  require.NotNil(t,o.TLS)
 })
 t.Run("tuic",func(t *testing.T){
  var o TUICOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001","password":"test","congestion_control":"bbr","udp_over_stream":true,"zero_rtt_handshake":true,"heartbeat":"10s","tls":{"enabled":true}}`),&o))
  require.True(t,o.UDPOverStream)
  require.Empty(t,o.UDPRelayMode)
  require.Equal(t,"bbr",o.CongestionControl)
  require.True(t,o.ZeroRTTHandshake)
 })
}

func TestNFAppNaiveSSHOptions(t *testing.T) {
 ctx:=context.Background()
 t.Run("naive",func(t *testing.T){
  for _,raw:=range []string{
   `{"server":"example.org","server_port":443,"username":"test","password":"test","stream_receive_window":"16 MB","tls":{"enabled":true,"server_name":"example.org"}}`,
   `{"server":"example.org","server_port":443,"username":"test","password":"test","quic":true,"stream_receive_window":"2 MB","quic_session_receive_window":"6 MB","udp_over_tcp":{"enabled":true},"extra_headers":{"X-Test":["value"]},"tls":{"enabled":true,"server_name":"example.org"}}`,
  } {
   var o NaiveOutboundOptions
   require.NoError(t,json.UnmarshalContext(ctx,[]byte(raw),&o))
   require.NotNil(t,o.TLS)
   require.True(t,o.TLS.Enabled)
   require.Equal(t,"example.org",o.TLS.ServerName)
   require.Equal(t,"test",o.Username)
   if o.QUIC {
    require.EqualValues(t,2*1024*1024,o.ReceiveWindow.Value())
    require.EqualValues(t,6*1024*1024,o.QUICSessionReceiveWindow.Value())
    require.NotNil(t,o.UDPOverTCP)
    require.True(t,o.UDPOverTCP.Enabled)
    require.Equal(t,"value",o.ExtraHeaders.Build().Get("X-Test"))
   } else {
    require.EqualValues(t,16*1024*1024,o.ReceiveWindow.Value())
    require.Nil(t,o.UDPOverTCP)
   }
  }
 })
 t.Run("ssh",func(t *testing.T){
  var o SSHOutboundOptions
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(`{"server":"example.org","server_port":22,"user":"test","private_key_path":"/test/key","private_key_passphrase":"test","host_key":["ssh-ed25519 test"],"host_key_algorithms":["ssh-ed25519"],"client_version":"SSH-2.0-Test","cipher":["aes128-ctr"],"mac":["hmac-sha2-256"],"kex_algorithm":["curve25519-sha256"]}`),&o))
  require.Equal(t,"test",o.User)
  require.Equal(t,"/test/key",o.PrivateKeyPath)
  require.Equal(t,"test",o.PrivateKeyPassphrase)
  require.Len(t,o.HostKey,1)
  require.Equal(t,"ssh-ed25519",o.HostKeyAlgorithms[0])
  require.Equal(t,"SSH-2.0-Test",o.ClientVersion)
  require.Equal(t,"aes128-ctr",o.Cipher[0])
  require.Equal(t,"hmac-sha2-256",o.MAC[0])
  require.Equal(t,"curve25519-sha256",o.KexAlgorithm[0])
 })
}
