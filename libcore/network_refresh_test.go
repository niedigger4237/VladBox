package libcore

import (
	"context"
	"errors"
	"slices"
	"testing"
)

func TestAndroidRecoveryOwnership(t *testing.T) {
	failure := errors.New("native recovery failed")
	for _, tc := range []struct {
		name string
		physical, handled bool
		coordErr, endpointErr error
		want []string
		wantErr error
	}{
		{"coordinated", true, true, nil, nil, []string{"coordinate", "dns"}, nil},
		{"coordinated-error", true, true, failure, nil, []string{"coordinate", "dns"}, failure},
		{"admission-error", true, false, failure, nil, []string{"coordinate", "dns"}, failure},
		{"legacy", true, false, nil, nil, []string{"coordinate", "reset", "dns", "endpoint"}, nil},
		{"legacy-error", true, false, nil, failure, []string{"coordinate", "reset", "dns", "endpoint"}, failure},
		{"dns-only-or-manual", false, false, nil, nil, []string{"reset", "dns", "endpoint"}, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var events []string
			record := func(event string) { events = append(events, event) }
			err := runAndroidNetworkRefresh(t.Context(), tc.physical,
				func(context.Context) (bool, error) { record("coordinate"); return tc.handled, tc.coordErr },
				func(context.Context) { record("reset") },
				func() { record("dns") },
				func(context.Context) error { record("endpoint"); return tc.endpointErr },
			)
			if !errors.Is(err, tc.wantErr) || !slices.Equal(events, tc.want) {
				t.Fatalf("events=%v error=%v want=%v %v", events, err, tc.want, tc.wantErr)
			}
		})
	}
}

func TestAndroidRecoveryCancellation(t *testing.T) {
	for _, boundary := range []string{"before", "rejection", "reset", "handled"} {
		t.Run(boundary, func(t *testing.T) {
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			if boundary == "before" { cancel() }
			var events []string
			err := runAndroidNetworkRefresh(ctx, true,
				func(context.Context) (bool, error) {
					events = append(events, "coordinate")
					if boundary == "rejection" || boundary == "handled" { cancel() }
					if boundary == "handled" { return true, ctx.Err() }
					return false, nil
				},
				func(context.Context) { events = append(events, "reset"); cancel() },
				func() { events = append(events, "dns") },
				func(context.Context) error { t.Error("canceled request restarted endpoint"); return nil },
			)
			want := map[string][]string{"before":nil, "rejection":{"coordinate"}, "reset":{"coordinate","reset","dns"}, "handled":{"coordinate","dns"}}[boundary]
			if !errors.Is(err,context.Canceled) || !slices.Equal(events,want) {
				t.Fatalf("events=%v error=%v want=%v",events,err,want)
			}
		})
	}
}
