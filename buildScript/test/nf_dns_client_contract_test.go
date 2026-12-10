// Host-only contract tests, copied into the verified NF-Core checkout by CI.
// Uses the real December client and router, not a Kotlin or JSON mock.
package dns

import (
	"context"
	"net/netip"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json"

	mDNS "github.com/miekg/dns"
	"github.com/stretchr/testify/require"
)

func TestDNSNFAppClientDefaults(t *testing.T) {
	client := NewClient(ClientOptions{
		Context: context.Background(),
		Logger: log.NewNOPFactory().Logger(),
	})
	require.Equal(t, 10*time.Second, client.timeout)
	require.Equal(t, uint32(1024), client.cacheCapacity)
	require.Zero(t, client.optimisticTimeout)

	var opts option.DNSOptions
	require.NoError(t, json.UnmarshalContext(context.Background(), []byte(`{
		"timeout":"5s","cache_capacity":4096,
		"optimistic":{"enabled":true,"timeout":"30s"}
	}`), &opts))
	require.Equal(t, 5*time.Second, time.Duration(opts.Timeout))
	require.Equal(t, uint32(4096), opts.CacheCapacity)
	require.NotNil(t, opts.Optimistic)
	require.True(t, opts.Optimistic.Enabled)
	require.Equal(t, 30*time.Second, time.Duration(opts.Optimistic.Timeout))
}

func TestDNSNFAppEvaluateTTLRespond(t *testing.T) {
	direct := &fakeDNSTransport{tag:"dns-direct", address:netip.MustParseAddr("192.0.2.1")}
	final := &fakeDNSTransport{tag:"final", address:netip.MustParseAddr("192.0.2.2")}
	router := raceTestRouter(t, direct, final)
	var raw []option.DNSRule
	require.NoError(t, json.UnmarshalContext(context.Background(), []byte(`[
		{"query_type":["A","AAAA"],"action":"evaluate","server":"dns-direct","tag":"nf-eval-test","rewrite_ttl":45,"timeout":"3s","disable_cache":true,"remove_client_subnet":true},
		{"match_response":"nf-eval-test","response_rcode":"NOERROR","action":"respond"}
	]`), &raw))
	_, err := validateLegacyDNSModeDisabledRules(nil, raw, nil)
	require.NoError(t, err)
	require.NoError(t, validateRuleActionServers(raw, router.transport))
	require.Equal(t, 3*time.Second, time.Duration(raw[0].DefaultOptions.EvaluateOptions.Timeout))
	result := raceTestExchange(router, raceTestRules(t, raw))
	require.NoError(t, result.err)
	require.Equal(t, netip.MustParseAddr("192.0.2.1"), responseAddress(t, result.response))
	require.Equal(t, uint32(45), result.response.Answer[0].Header().Ttl)
	require.Equal(t, int32(1), direct.queryCount.Load())
	require.Zero(t, final.queryCount.Load())
}

func TestDNSNFAppECSCacheIsolation(t *testing.T) {
	prefix := netip.MustParsePrefix("192.0.2.0/24")
	client := NewClient(ClientOptions{
		Context: context.Background(),
		Logger: log.NewNOPFactory().Logger(),
		ClientSubnet: prefix,
	})
	transport := &fakeDNSTransport{tag:"dns-direct", address:netip.MustParseAddr("192.0.2.1")}
	message := new(mDNS.Msg).SetQuestion("cache.example.org.", mDNS.TypeA)
	message.SetEdns0(1232, false)
	message = SetClientSubnet(message, netip.MustParsePrefix("198.51.100.0/24"))
	normal := adapter.DNSQueryOptions{}
	remove := adapter.DNSQueryOptions{RemoveClientSubnet:true}
	require.Equal(t, prefix, clientSubnetFromMessage(client.prepareExchangeMessage(message.Copy(), normal)))
	require.False(t, clientSubnetFromMessage(client.prepareExchangeMessage(message.Copy(), remove)).IsValid())
	withECS := client.newCacheKey(transport, message.Question[0], message, normal)
	withoutECS := client.newCacheKey(transport, message.Question[0], message, remove)
	require.NotEqual(t, withECS, withoutECS)
	require.NotEqual(t, withECS.persistentName(), withoutECS.persistentName())
	for _, opts := range []adapter.DNSQueryOptions{normal, remove, normal, remove} {
		_, err := client.Exchange(context.Background(), transport, message.Copy(), opts, nil)
		require.NoError(t, err)
	}
	require.Equal(t, int32(2), transport.queryCount.Load())
}
