// Host contract for the application's IPv4-only managed FakeIP transport.
package fakeip

import (
 "context"
 "net/netip"
 "testing"
 "github.com/sagernet/sing-box/adapter"
 "github.com/sagernet/sing-box/log"
 "github.com/sagernet/sing-box/option"
 "github.com/sagernet/sing/common/json"
 mDNS "github.com/miekg/dns"
 "github.com/stretchr/testify/require"
)

func TestDNSNFAppFakeIP(t *testing.T) {
 ctx := context.Background()
 var options option.FakeIPDNSServerOptions
 require.NoError(t, json.UnmarshalContext(ctx, []byte(`{"inet4_range":"198.18.0.0/15"}`), &options))
 raw, err := NewTransport(ctx, log.NewNOPFactory().Logger(), "dns-fake", options)
 require.NoError(t, err)
 transport := raw.(adapter.FakeIPTransport)
 store := transport.Store()
 require.NoError(t, store.Start())
 defer func(){ require.NoError(t, store.Close()) }()
 query := new(mDNS.Msg).SetQuestion("fake.example.org.", mDNS.TypeA)
 response, err := transport.Exchange(ctx, query)
 require.NoError(t, err)
 require.Len(t, response.Answer, 1)
 address, ok := netip.AddrFromSlice(response.Answer[0].(*mDNS.A).A)
 require.True(t, ok)
 address = address.Unmap()
 require.True(t, netip.MustParsePrefix("198.18.0.0/15").Contains(address))
 domain, found := store.Lookup(address)
 require.True(t, found)
 require.Equal(t, "fake.example.org", domain)
 again, err := transport.Exchange(ctx, query)
 require.NoError(t, err)
 require.Equal(t, response.Answer[0].String(), again.Answer[0].String())
 v6, err := transport.Exchange(ctx, new(mDNS.Msg).SetQuestion("fake.example.org.", mDNS.TypeAAAA))
 require.NoError(t, err)
 require.Equal(t, mDNS.RcodeSuccess, v6.Rcode)
 require.Empty(t, v6.Answer)
 _, err = transport.Exchange(ctx, new(mDNS.Msg).SetQuestion("fake.example.org.", mDNS.TypeTXT))
 require.Error(t, err)
}

func TestDNSNFAppFakeIPRejectSmallPool(t *testing.T) {
 ctx := context.Background()
 var options option.FakeIPDNSServerOptions
 require.NoError(t, json.UnmarshalContext(ctx, []byte(`{"inet4_range":"198.18.0.0/31"}`), &options))
 _, err := NewTransport(ctx, log.NewNOPFactory().Logger(), "dns-fake", options)
 require.ErrorContains(t, err, "at least 2 host bits")
}
