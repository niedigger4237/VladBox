// Exercise the actual December route parser and matcher with the managed rule shape.
package rule

import (
 "context"
 "fmt"
 "net/netip"
 "testing"

 "github.com/sagernet/sing-box/adapter"
 "github.com/sagernet/sing-box/log"
 "github.com/sagernet/sing-box/option"
 "github.com/sagernet/sing/common/json"
 "github.com/stretchr/testify/require"
)

func TestNFAppLogicalRouteContract(t *testing.T) {
 ctx:=context.Background()
 logger:=log.NewNOPFactory().Logger()
 makeRule:=func(raw string) adapter.Rule {
  var opts option.Rule
  require.NoError(t,json.UnmarshalContext(ctx,[]byte(raw),&opts))
  result,err:=NewRule(ctx,logger,opts,true)
  require.NoError(t,err)
  return result
 }
 // A native default rule combines destination domain and address as alternatives.
 native:=makeRule(`{"domain":["example.org"],"ip_cidr":["192.0.2.0/24"],"outbound":"proxy"}`)
 children:=`[{"domain":["example.org"]},{"ip_cidr":["192.0.2.0/24"]},{"port":[443],"port_range":["8000:9000"]},{"user_id":[12345]},{"package_name_regex":["^com[.]example[.]app$"]}]`
 andRule:=makeRule(fmt.Sprintf(`{"type":"logical","mode":"and","rules":%s,"outbound":"proxy"}`,children))
 orRule:=makeRule(fmt.Sprintf(`{"type":"logical","mode":"or","rules":%s,"outbound":"proxy"}`,children))
 notRule:=makeRule(fmt.Sprintf(`{"type":"logical","mode":"and","invert":true,"rules":%s,"action":"reject"}`,children))
 cases:=[]struct{
  name,domain,ip string
  port uint16
  owner *adapter.ConnectionOwner
  native,and,or bool
 }{
  {"all","example.org","192.0.2.1",443,&adapter.ConnectionOwner{UserId:12345,AndroidPackageNames:[]string{"com.example.app"}},true,true,true},
  {"port range","example.org","192.0.2.1",8443,&adapter.ConnectionOwner{UserId:12345,AndroidPackageNames:[]string{"com.example.app"}},true,true,true},
  {"domain only","example.org","198.51.100.1",80,nil,true,false,true},
  {"ip only","other.org","192.0.2.1",80,nil,true,false,true},
  {"unknown owner","example.org","192.0.2.1",443,nil,true,false,true},
  {"wrong package","example.org","192.0.2.1",443,&adapter.ConnectionOwner{UserId:12345,AndroidPackageNames:[]string{"com.other.app"}},true,false,true},
  {"none","other.org","198.51.100.1",80,nil,false,false,false},
 }
 for _,tc:=range cases {
  t.Run(tc.name,func(t *testing.T){
   meta:=testMetadata(tc.domain)
   meta.DestinationAddresses=[]netip.Addr{netip.MustParseAddr(tc.ip)}
   meta.Destination.Port=tc.port
   meta.ProcessInfo=tc.owner
   for _,check:=range []struct{rule adapter.Rule; want bool}{{native,tc.native},{andRule,tc.and},{orRule,tc.or},{notRule,!tc.and}} {
    copy:=meta
    copy.ResetRuleCache()
    require.Equal(t,check.want,check.rule.Match(&copy))
   }
  })
 }
}
