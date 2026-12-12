package libcore

import (
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
)

func TestSubscriptionRedirectOriginAndDowngrade(t *testing.T) {
	initial, _ := url.Parse("https://example.org/sub/fixture-secret?token=fixture")
	other, _ := url.Parse("https://other.example/redirect")
	first := &http.Request{URL: initial}
	scoped := http.Header{"X-Hwid": {"fixture-id"}, "Accept": {"application/json"}}
	for _, tc := range []struct {
		target string
		via []*http.Request
		insecure, refused, keep bool
	}{
		{"https://EXAMPLE.org:443/next", []*http.Request{first}, false, false, true},
		{"https://example.org:8443/next", []*http.Request{first}, false, false, false},
		{"https://other.example/next", []*http.Request{first}, false, false, false},
		{"https://example.org/return", []*http.Request{first, {URL: other}}, false, false, false},
		{"https://example.org/next", []*http.Request{first}, true, false, false},
		{"http://example.org/next", []*http.Request{first}, false, true, false},
		{"https://name:pass@example.org/next", []*http.Request{first}, false, true, false},
		{"https://example.org/next", make([]*http.Request,10), false, true, false},
	} {
		u, err := url.Parse(tc.target)
		if err != nil { t.Fatal(err) }
		next := &http.Request{URL:u, Header:scoped.Clone()}
		next.Header.Set("Referer", initial.String())
		next.Header.Set("Authorization", "Basic fixture")
		next.Header.Set("Cookie", "fixture")
		err = boundedSubscriptionRedirect(initial,scoped,tc.insecure,next,tc.via)
		if (err!=nil)!=tc.refused { t.Fatalf("unexpected redirect result: %v",err) }
		if tc.refused { continue }
		if next.Header.Get("Referer")!="" { t.Fatal("referer retained") }
		for _, key := range []string{"X-HWID","Accept","Authorization","Cookie"} {
			if (next.Header.Get(key)!="")!=tc.keep { t.Fatalf("incorrect scope for %s",key) }
		}
	}
}

func TestSubscriptionRedirectActualTLSChain(t *testing.T) {
	// Two distinct loopback HTTPS origins; no external traffic.
	received := make(chan http.Header, 2)
	var first *httptest.Server
	second := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request) {
		received <- r.Header.Clone()
		http.Redirect(w,r,first.URL+"/return",http.StatusFound)
	}))
	defer second.Close()
	first = httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request) {
		switch r.URL.Path {
		case "/sub/fixture-secret":
			http.Redirect(w,r,"/same",http.StatusFound)
		case "/same":
			if r.Header.Get("X-HWID")!="fixture-id" || r.Header.Get("Referer")!="" {
				t.Error("same-origin scope or referer incorrect")
			}
			http.Redirect(w,r,second.URL+"/other",http.StatusFound)
		default:
			received <- r.Header.Clone()
			_,_ = io.WriteString(w,"ok")
		}
	}))
	defer first.Close()
	client := first.Client()
	// httptest uses the same fixture certificate across these servers.
	initial,_ := url.Parse(first.URL+"/sub/fixture-secret?token=fixture")
	scoped := http.Header{"X-Hwid":{"fixture-id"}, "Accept":{"application/json"}}
	client.CheckRedirect = func(next *http.Request,via []*http.Request) error {
		return boundedSubscriptionRedirect(initial,scoped,false,next,via)
	}
	req,_ := http.NewRequest(http.MethodGet,initial.String(),nil)
	req.Header = scoped.Clone()
	req.Header.Set("Authorization","Basic fixture")
	req.Header.Set("Cookie","fixture")
	resp,err := client.Do(req)
	if err!=nil { t.Fatal(err) }
	defer resp.Body.Close()
	if resp.StatusCode!=http.StatusOK { t.Fatal("redirect chain failed") }
	for i:=0;i<2;i++ {
		select {
		case headers:=<-received:
			for _,key:=range []string{"Referer","X-HWID","Accept","Authorization","Cookie"} {
				if headers.Get(key)!="" { t.Fatalf("leaked %s",key) }
			}
		default: t.Fatal("missing redirect request")
		}
	}
}
