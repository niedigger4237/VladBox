package libcore

import (
	"errors"
	"net/http"
	"net/url"
	"strings"
)

func sameHTTPSOrigin(a, b *url.URL) bool {
	if a == nil || b == nil || a.Scheme != "https" || b.Scheme != "https" {
		return false
	}
	port := func(u *url.URL) string {
		if u.Port() == "" {
			return "443"
		}
		return u.Port()
	}
	return a.Hostname() != "" && strings.EqualFold(a.Hostname(), b.Hostname()) && port(a) == port(b)
}

// Bounded subscription requests must not forward automatically generated
// Referer URLs or reattach identity headers after an origin boundary.
func boundedSubscriptionRedirect(initial *url.URL, scoped http.Header, insecure bool, next *http.Request, via []*http.Request) error {
	if next == nil || next.URL == nil || initial == nil || len(via) >= 10 {
		return errors.New("subscription redirect refused")
	}
	// net/http may synthesize Referer from the preceding URL, including its
	// token-bearing path and query. Never send it on subscription redirects.
	next.Header.Del("Referer")
	if next.URL.User != nil || next.URL.Hostname() == "" ||
		(next.URL.Scheme != "http" && next.URL.Scheme != "https") {
		return errors.New("subscription redirect refused")
	}
	secure := initial.Scheme == "https"
	same := sameHTTPSOrigin(initial, next.URL)
	for _, previous := range via {
		if previous == nil || previous.URL == nil {
			return errors.New("subscription redirect refused")
		}
		secure = secure || previous.URL.Scheme == "https"
		same = same && sameHTTPSOrigin(initial, previous.URL)
	}
	if secure && next.URL.Scheme != "https" {
		return errors.New("subscription redirect refused")
	}
	if !same || insecure {
		for key := range scoped {
			next.Header.Del(key)
		}
		for _, key := range []string{"Authorization", "Proxy-Authorization", "Cookie", "Cookie2", "X-HWID", "X-Device-OS", "X-Ver-OS", "X-Device-Model"} {
			next.Header.Del(key)
		}
	}
	return nil
}
