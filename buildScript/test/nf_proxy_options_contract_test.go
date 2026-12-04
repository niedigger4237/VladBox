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
