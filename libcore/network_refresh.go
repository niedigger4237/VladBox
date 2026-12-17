package libcore

import "context"

// runAndroidNetworkRefresh preserves the embedded bridge's explicit DNS
// cache invalidation. A coordinated operation owns all endpoint recovery
// once admitted, even if a later phase fails. Never replay it in the bridge.
// Only a clean admission rejection allows the old network/endpoint sequence.
func runAndroidNetworkRefresh(ctx context.Context, physical bool,
	coordinate func(context.Context) (bool, error),
	reset func(context.Context),
	clearDNS func(),
	refreshEndpoints func(context.Context) error,
) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if physical {
		handled, err := coordinate(ctx)
		if handled || err != nil {
			clearDNS()
			return err
		}
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	reset(ctx)
	clearDNS()
	if err := ctx.Err(); err != nil {
		return err
	}
	return refreshEndpoints(ctx)
}
