package libcore

import "testing"

func TestSelectOutboundAndInvalidateDNS(t *testing.T) {
	for _, accepted := range []bool{false, true} {
		var selected string
		invalidations := 0
		result := selectOutboundAndInvalidateDNS("member", func(tag string) bool {
			selected = tag
			return accepted
		}, func() {
			if selected != "member" {
				t.Fatal("cache invalidated before selection")
			}
			invalidations++
		})
		if result != accepted || selected != "member" {
			t.Fatalf("unexpected selector result: %v, %q", result, selected)
		}
		want := 0
		if accepted {
			want = 1
		}
		if invalidations != want {
			t.Fatalf("accepted=%v: got %d invalidations, want %d", accepted, invalidations, want)
		}
	}
}
