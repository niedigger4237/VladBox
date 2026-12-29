package libcore

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strconv"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/boxapi"
)

// ProbeMasque is only for a new, one-use generator instance. In contrast to
// UrlTest it must never fall back to the main VPN or the system HTTP client.
func (b *BoxInstance) ProbeMasque() (string, error) {
	ctx, client, owner, err := b.masqueProbeOwner()
	if err != nil {
		return "", err
	}
	defer client.CloseIdleConnections()
	return verifyMasqueProbe(ctx, client, owner)
}

func (b *BoxInstance) masqueProbeOwner() (context.Context, *http.Client, adapter.NFMasqueSessionDiagnosticsProvider, error) {
	if b != nil {
		b.access.Lock()
		defer b.access.Unlock()
		if b.state == 1 && b.Box != nil && b.ctx != nil && b.ctx.Err() == nil && b.selector == nil {
			out := b.Outbound().Default()
			if owner, ok := out.(adapter.NFMasqueSessionDiagnosticsProvider); ok && out.Tag() == "proxy" {
				return b.ctx, boxapi.CreateProxyHttpClient(b.Box, nil), owner, nil
			}
		}
	}
	return nil, nil, nil, errors.New("MASQUE probe unavailable")
}

func verifyMasqueProbe(parent context.Context, client *http.Client, owner adapter.NFMasqueSessionDiagnosticsProvider) (string, error) {
	ctx, cancel := context.WithTimeout(parent, 10*time.Second)
	defer cancel()
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.gstatic.com/generate_204", nil)
	if err != nil {
		return "", errors.New("invalid MASQUE probe")
	}
	start := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		return "", errors.New("MASQUE HTTPS probe failed")
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusNoContent {
		return "", errors.New("unexpected MASQUE probe status")
	}
	if n, err := io.Copy(io.Discard, io.LimitReader(resp.Body, 1)); err != nil || n != 0 {
		return "", errors.New("incomplete MASQUE probe")
	}
	elapsed := time.Since(start)
	d := owner.NFMasqueSessionDiagnostics()
	if ctx.Err() != nil {
		return "", ctx.Err()
	}
	// On a fresh S71 tunnel sequence 1 is the first publication. A second
	// publication may split DNS and HTTPS. Never remember that candidate.
	wire := sessionMetrics(d, 0, 0)
	if d.SessionID != 1 || wire == "" {
		return "", errors.New("MASQUE probe session changed")
	}
	return strconv.FormatInt(max(1, elapsed.Milliseconds()), 10) + "|" + wire, nil
}
