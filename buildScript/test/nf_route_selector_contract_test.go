// Host regression for the pinned December router and actual group implementations.
package route

import (
 "context"
 "errors"
 "net"
 "testing"
 "github.com/sagernet/sing-box/adapter"
 C "github.com/sagernet/sing-box/constant"
 "github.com/sagernet/sing-box/log"
 "github.com/sagernet/sing-box/nekoutils"
 "github.com/sagernet/sing-box/option"
 "github.com/sagernet/sing-box/protocol/group"
 M "github.com/sagernet/sing/common/metadata"
 N "github.com/sagernet/sing/common/network"
 "github.com/sagernet/sing/service"
 "github.com/stretchr/testify/require"
)

type nfRouteMember struct {
 adapter.Outbound
 tag string
 networks []string
 fail bool
 calls int
}
func (m *nfRouteMember) Tag() string { return m.tag }
func (m *nfRouteMember) Type() string { return C.TypeDirect }
func (m *nfRouteMember) Network() []string { return m.networks }
func (m *nfRouteMember) DialContext(context.Context,string,M.Socksaddr)(net.Conn,error) {
 m.calls++
 if m.fail { return nil,errors.New("test dial failure") }
 a,b:=net.Pipe()
 b.Close()
 return a,nil
}

type nfRouteManager struct { adapter.OutboundManager; members map[string]adapter.Outbound }
func (m *nfRouteManager) Outbound(tag string)(adapter.Outbound,bool) { v,ok:=m.members[tag];return v,ok }

type nfRouteCloser struct { closes int }
func (c *nfRouteCloser) Close()error { c.closes++;return nil }

func TestNFAppRouteSelectorContract(t *testing.T) {
 a:=&nfRouteMember{tag:"member-a",networks:[]string{N.NetworkTCP,N.NetworkUDP}}
 b:=&nfRouteMember{tag:"member-b",networks:[]string{N.NetworkTCP}}
 ctx:=service.ContextWith[adapter.OutboundManager](context.Background(),&nfRouteManager{members:map[string]adapter.Outbound{a.tag:a,b.tag:b}})
 old:=nekoutils.Selector_OnProxySelected
 defer func(){nekoutils.Selector_OnProxySelected=old}()
 var callbacks []string
 nekoutils.Selector_OnProxySelected=func(selector,member string){callbacks=append(callbacks,selector+":"+member)}
 for _, interrupt:=range []bool{false,true} {
  raw,err:=group.NewSelector(ctx,nil,log.NewNOPFactory().Logger(),"proxy",option.SelectorOutboundOptions{
   GroupCommonOption:option.GroupCommonOption{Outbounds:[]string{a.tag,b.tag}},
   Default:a.tag,InterruptExistConnections:interrupt,
  })
  require.NoError(t,err)
  selector:=raw.(*group.Selector)
  require.NoError(t,selector.Start(adapter.StartStateStart,nil))
  chain,err:=resolveOutbound(ctx,selector,N.NetworkTCP,false)
  require.NoError(t,err)
  require.Equal(t,[]adapter.Outbound{selector,a},chain)
  closer:=&nfRouteCloser{}
  done:=registerInterrupt(chain,closer,func(error){})
  before:=len(callbacks)
  require.False(t,selector.SelectOutbound("missing"))
  require.True(t,selector.SelectOutbound(a.tag))
  require.Len(t,callbacks,before)
  require.Zero(t,closer.closes)
  require.True(t,selector.SelectOutbound(b.tag))
  require.Equal(t,"proxy:member-b",callbacks[before])
  require.Len(t,callbacks,before+1)
  if interrupt { require.Equal(t,1,closer.closes) } else { require.Zero(t,closer.closes) }
  done(nil)
  chain,err=resolveOutbound(ctx,selector,N.NetworkTCP,false)
  require.NoError(t,err)
  require.Equal(t,[]adapter.Outbound{selector,b},chain)
  _,err=resolveOutbound(ctx,selector,N.NetworkUDP,false)
  require.Error(t,err)
  // Explicit route to A bypasses the selector and remains pinned after switch.
  chain,err=resolveOutbound(ctx,a,N.NetworkUDP,false)
  require.NoError(t,err)
  require.Equal(t,[]adapter.Outbound{a},chain)
 }
}

func TestNFAppRouteFallbackContract(t *testing.T) {
 a:=&nfRouteMember{tag:"a",networks:[]string{N.NetworkTCP},fail:true}
 b:=&nfRouteMember{tag:"b",networks:[]string{N.NetworkTCP}}
 ctx:=service.ContextWith[adapter.OutboundManager](context.Background(),&nfRouteManager{members:map[string]adapter.Outbound{"a":a,"b":b}})
 raw,err:=group.NewFallback(ctx,nil,log.NewNOPFactory().Logger(),"fallback",option.FallbackOutboundOptions{Outbounds:[]string{"a","b"}})
 require.NoError(t,err)
 fallback:=raw.(*group.Fallback)
 require.NoError(t,fallback.Start(adapter.StartStateStart,nil))
 chain,err:=resolveOutbound(ctx,fallback,N.NetworkTCP,false)
 require.NoError(t,err)
 require.Equal(t,[]adapter.Outbound{fallback},chain)
 conn,err:=chain[0].DialContext(ctx,N.NetworkTCP,M.Socksaddr{})
 require.NoError(t,err)
 require.NoError(t,conn.Close())
 require.Equal(t,1,a.calls)
 require.Equal(t,1,b.calls)
 require.Equal(t,b,fallback.Selected(N.NetworkTCP))
}
