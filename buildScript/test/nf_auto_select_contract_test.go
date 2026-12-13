// The fixtures are the actual output of the managed Kotlin serializers.
// Decode the entire mobile config. Never bring up a TUN or install routes on CI.
package integration

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"testing"

	box "github.com/sagernet/sing-box"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/group"
	"github.com/sagernet/sing/common/json"
)

func TestKotlinAutoSelect(t *testing.T) {
	dir := os.Getenv("NF_AUTO_SELECT_FIXTURES")
	if dir == "" {
		t.Fatal("missing Kotlin fixture directory")
	}
	for _, prefix := range []string{"", "user-", "refreshed-"} {
		expected := 14
		if prefix != "" {
			expected = 25
			if prefix == "refreshed-" {
				expected = 24
			}
		}
		for _, strategy := range []string{"leastLoad", "leastPing", "random", "roundRobin"} {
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
					for _, m := range status.Members {
						proxy, found := b.Outbound().Outbound(m.Outbound)
						if !found || proxy.Type() != C.TypeVLESS {
							t.Fatal("unsafe member")
						}
					}
					for _, network := range []string{"tcp", "udp"} {
						member, err := auto.SelectForConnection(ctx, network)
						if strategy == "leastLoad" || strategy == "leastPing" {
							if member != nil || !errors.Is(err, group.ErrNoEligibleMember) {
								t.Fatal("unverified route")
							}
						} else if err != nil || member.Type() != C.TypeVLESS {
							t.Fatal("dispatch failed", err)
						}
					}
				})
			}
		}
	}
}
