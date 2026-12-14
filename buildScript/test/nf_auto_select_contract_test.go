// The fixtures are the actual output of the managed Kotlin serializers.
// Decode the entire mobile config. Never bring up a TUN or install routes on CI.
package integration

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	box "github.com/sagernet/sing-box"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/group"
	"github.com/sagernet/sing/common/json"
	M "github.com/sagernet/sing/common/metadata"
)

func TestKotlinAutoSelect(t *testing.T) {
	dir := os.Getenv("NF_AUTO_SELECT_FIXTURES")
	if dir == "" {
		t.Fatal("missing Kotlin fixture directory")
	}
	for _, prefix := range []string{"", "user-", "refreshed-", "automatic-", "xhttp-", "mixed-"} {
		expected := 14
		if prefix != "" && prefix != "xhttp-" {
			expected = 25
			if prefix == "refreshed-" {
				expected = 24
			}
		}
		automatic := prefix == "automatic-" || prefix == "mixed-"
		types := []string{C.TypeVLESS, C.TypeVLESS, C.TypeVMess, C.TypeTrojan, C.TypeShadowsocks, C.TypeHysteria2, C.TypeSOCKS, C.TypeHTTP}
		if automatic {
			expected = len(types)
		}
		strategies := []string{"leastLoad", "leastPing", "random", "roundRobin"}
		if prefix == "" || prefix == "xhttp-" {
			strategies = append(strategies, "weightedRandom", "weightedRoundRobin")
		}
		for _, strategy := range strategies {
			for mode := 0; mode < 5; mode++ {
				name := prefix + fmt.Sprintf("%s-%d", strategy, mode)
				t.Run(name, func(t *testing.T) {
					data, err := os.ReadFile(filepath.Join(dir, name+".json"))
					if err != nil {
						t.Fatal(err)
					}
					ctx := include.Context(t.Context())
					var options option.Options
					if err = json.UnmarshalContext(ctx, data, &options); err != nil {
						t.Fatal(err)
					}
					if len(options.Inbounds) < 2 {
						t.Fatal("missing service listeners")
					}
					// Equivalent to the native check command. No listener has been started yet.
					checked, err := box.New(box.Options{Context: ctx, Options: options})
					if err != nil {
						t.Fatal(err)
					}
					checked.Close()
					// Keep group, members, route and DNS exactly as serialized by Android.
					ctx = include.Context(t.Context())
					var runtime option.Options
					if err = json.UnmarshalContext(ctx, data, &runtime); err != nil {
						t.Fatal(err)
					}
					runtime.Inbounds = nil
					b, err := box.New(box.Options{Context: ctx, Options: runtime})
					if err != nil {
						t.Fatal(err)
					}
					defer b.Close()
					if err = b.Start(); err != nil {
						t.Fatal(err)
					}
					out := b.Outbound().Default()
					if mode%2 == 1 {
						selector, ok := out.(*group.Selector)
						if !ok || !selector.SelectOutbound("ordinary") || selector.Selected("tcp").Tag() != "ordinary" ||
							!selector.SelectOutbound("auto") {
							t.Fatal("selector hot switch failed")
						}
						out = selector.Selected("tcp")
					}
					auto, ok := out.(*group.AutoSelect)
					if !ok || len(auto.All()) != expected || auto.Selected("tcp") != nil {
						t.Fatal("missing group or sticky route")
					}
					status, err := auto.Status()
					if err != nil || status.Strategy != strategy || len(status.Members) != expected || status.State != "running" {
						t.Fatal("unexpected status", err)
					}
					guarded := make(map[string]bool)
					for _, o := range options.Outbounds {
						if opts, ok := o.Options.(option.DialerOptionsWrapper); ok && opts.TakeDialerOptions().NFPublicServerOnly {
							guarded[o.Tag] = true
						}
					}
					selected := make(map[string]string)
					for index, m := range status.Members {
						want := C.TypeVLESS
						if automatic {
							want = types[index]
						}
						if guarded[m.Outbound] != (automatic && index > 0) {
							t.Fatal("wrong transport scope", index)
						}
						delete(guarded, m.Outbound)
						selected[m.Outbound] = want
						proxy, found := b.Outbound().Outbound(m.Outbound)
						if !found || proxy.Type() != want {
							t.Fatal("unsafe member")
						}
						// The synthetic hosts resolver supplies only loopback and ULA.
						// A public target behind the proxy must not affect this decision.
						if automatic && index > 0 && mode == 0 && strategy == "random" {
							probe, cancel := context.WithTimeout(ctx, 2*time.Second)
							conn, dialErr := proxy.DialContext(probe, "tcp", M.ParseSocksaddr("8.8.8.8:443"))
							// gRPC returns a stream before its HTTP/2 handshake completes.
							if dialErr == nil && want == C.TypeVLESS {
								_, dialErr = conn.Read(make([]byte, 1))
							}
							cancel()
							if conn != nil {
								conn.Close()
							}
							if dialErr == nil || !strings.Contains(dialErr.Error(), "no permitted public transport server address") {
								t.Fatalf("%s did not enforce server scope: %v", want, dialErr)
							}
						}
					}
					if len(guarded) != 0 {
						t.Fatal("policy outside group")
					}
					if automatic {
						auto.InterfaceUpdated(ctx)
					}
					for _, network := range []string{"tcp", "udp"} {
						if strategy == "weightedRoundRobin" {
							counts := map[string]int{}
							for range 19 {
								chosen, e := auto.SelectForConnection(ctx, network)
								if e != nil {
									t.Fatal(e)
								}
								counts[chosen.Tag()]++
							}
							for i, m := range status.Members {
								want := 1
								if i == 0 {
									want = 5
								} else if i == 1 {
									want = 2
								}
								if counts[m.Outbound] != want {
									t.Fatal("incorrect member share", network, i)
								}
							}
						}
						member, err := auto.SelectForConnection(ctx, network)
						if strategy == "leastLoad" || strategy == "leastPing" {
							if member != nil || !errors.Is(err, group.ErrNoEligibleMember) {
								t.Fatal("unverified route")
							}
						} else if err != nil || member == nil || member.Type() != selected[member.Tag()] || (network == "udp" && member.Type() == C.TypeHTTP) {
							t.Fatal("dispatch failed", err)
						}
					}
				})
			}
		}
	}
}
