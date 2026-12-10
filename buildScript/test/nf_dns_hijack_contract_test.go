// Exercise the December TCP DNS hijack framing and concurrent response path.
package dns

import (
 "context"
 "encoding/binary"
 "io"
 "net"
 "testing"
 "time"
 "github.com/sagernet/sing-box/adapter"
 mDNS "github.com/miekg/dns"
 "github.com/stretchr/testify/require"
)

type nfAppHijackRouter struct { adapter.DNSRouter }
func (nfAppHijackRouter) ExchangeAsync(_ context.Context, msg *mDNS.Msg, _ adapter.DNSQueryOptions, cb func(*mDNS.Msg,error)) {
 response := new(mDNS.Msg).SetReply(msg)
 response.Answer = []mDNS.RR{&mDNS.A{Hdr:mDNS.RR_Header{Name:msg.Question[0].Name,Rrtype:mDNS.TypeA,Class:mDNS.ClassINET,Ttl:60},A:net.IPv4(192,0,2,1)}}
 go cb(response,nil)
}

func TestDNSNFAppTCPHijack(t *testing.T) {
 ctx, cancel := context.WithCancel(context.Background())
 defer cancel()
 client, server := net.Pipe()
 defer client.Close()
 defer server.Close()
 require.NoError(t, client.SetDeadline(time.Now().Add(5*time.Second)))
 done := make(chan error,1)
 go func(){ done <- NewDNSConnection(ctx,nfAppHijackRouter{},server,adapter.InboundContext{}) }()
 for _, id := range []uint16{123,456} {
  query := new(mDNS.Msg).SetQuestion("hijack.example.org.",mDNS.TypeA)
  query.Id=id
  wire,err:=query.Pack()
  require.NoError(t,err)
  require.NoError(t,binary.Write(client,binary.BigEndian,uint16(len(wire))))
  _,err=client.Write(wire)
  require.NoError(t,err)
 }
 ids:=map[uint16]bool{}
 for range 2 {
  var length uint16
  require.NoError(t,binary.Read(client,binary.BigEndian,&length))
  require.Positive(t,length)
  data:=make([]byte,length)
  _,err:=io.ReadFull(client,data)
  require.NoError(t,err)
  var response mDNS.Msg
  require.NoError(t,response.Unpack(data))
  require.True(t,response.Response)
  require.Len(t,response.Answer,1)
  require.Equal(t,"192.0.2.1",response.Answer[0].(*mDNS.A).A.String())
  ids[response.Id]=true
 }
 require.Equal(t,map[uint16]bool{123:true,456:true},ids)
 require.NoError(t,client.Close())
 select {
 case <-done:
 case <-time.After(5*time.Second): t.Fatal("DNS connection did not close")
 }
}
