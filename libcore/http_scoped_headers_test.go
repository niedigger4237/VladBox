package libcore

import (
    "net/http"
    "net/url"
    "testing"
)

func TestScopedHeadersRedirect(t *testing.T) {
    r := NewHttpClient().NewRequest().(*httpRequest)
    if err := r.SetURL("https://example.org/sub"); err != nil { t.Fatal(err) }
    r.SetScopedHeader("X-HWID", "fixture")
    for _, tc := range []struct{ url string; keep bool }{
        {"https://EXAMPLE.org:443/next", true},
        {"https://example.org:8443/next", false},
        {"https://other.example/next", false},
        {"http://example.org/next", false},
    } {
        u, err := url.Parse(tc.url)
        if err != nil { t.Fatal(err) }
        next := &http.Request{URL: u, Header: r.request.Header.Clone()}
        if err := r.redirectPolicy(next, []*http.Request{&r.request}); err != nil { t.Fatal(err) }
        if (next.Header.Get("X-HWID") != "") != tc.keep { t.Fatalf("incorrect scope for %s", tc.url) }
    }
}

func TestScopedHeadersRejectInsecureRedirect(t *testing.T) {
    r := NewHttpClient().NewRequest().(*httpRequest)
    if err := r.SetURL("https://example.org/sub"); err != nil { t.Fatal(err) }
    r.SetScopedHeader("X-HWID", "fixture")
    r.AllowInsecure()
    next := &http.Request{URL: r.request.URL, Header: r.request.Header.Clone()}
    if err := r.redirectPolicy(next, []*http.Request{&r.request}); err != nil { t.Fatal(err) }
    if next.Header.Get("X-HWID") != "" { t.Fatal("scoped header retained with insecure TLS") }
}
