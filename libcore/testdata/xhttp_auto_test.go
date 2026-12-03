package xhttp

import (
    "context"
    "errors"
    "io"
    "net"
    "net/http"
    "net/http/httptrace"
    "strings"
    "time"
    "sync/atomic"
    "testing"

    "github.com/sagernet/sing-box/option"
)

func TestNieFiggerXHTTPAutoMode(t *testing.T) {
	for _, tc := range []struct {
		mode string
		reality, download bool
		want string
	}{
		{"auto", false, false, "packet-up"},
		{"auto", false, true, "packet-up"},
		{"auto", true, false, "stream-one"},
		{"auto", true, true, "stream-up"},
		{"packet-up", true, false, "packet-up"},
		{"stream-up", false, false, "stream-up"},
	} {
		if got := resolveClientMode(tc.mode, tc.reality, tc.download); got != tc.want {
			t.Fatalf("mode %s reality %v download %v: got %s want %s", tc.mode, tc.reality, tc.download, got, tc.want)
		}
	}
}

// Exercise the production pool manager, without a remote server or TLS.
type nfTestXmuxConn struct {
    closes atomic.Int32
}

func (c *nfTestXmuxConn) Close() { c.closes.Add(1) }
func (c *nfTestXmuxConn) IsClosed() bool { return c.closes.Load() != 0 }

func nfTestXmuxManager() *XmuxManager {
    return NewXmuxManager(option.V2RayXHTTPXmuxOptions{}, func() XmuxConn {
        return &nfTestXmuxConn{}
    })
}

func TestNieFiggerXHTTPHandoverReopensPools(t *testing.T) {
    for _, split := range []bool{false, true} {
        name := "shared"
        if split { name = "split" }
        t.Run(name, func(t *testing.T) {
            ctx := context.Background()
            main := nfTestXmuxManager()
            client := &Client{xmuxManager: main}
            managers := []*XmuxManager{main}
            if split {
                client.xmuxManager2 = nfTestXmuxManager()
                managers = append(managers, client.xmuxManager2)
            }
            // Simulate repeated interface updates, with a fresh acquisition
            // after every reset. No terminal state may poison a new pool.
            for cycle := 0; cycle < 3; cycle++ {
                old := make([]*XmuxClient, len(managers))
                for i, m := range managers {
                    old[i] = m.GetXmuxClient(ctx)
                }
                if err := client.Close(); err != nil { t.Fatal(err) }
                for i, m := range managers {
                    if !old[i].XmuxConn.IsClosed() {
                        t.Fatalf("cycle %d pool %d: idle connection retained", cycle, i)
                    }
                    fresh := m.GetXmuxClient(ctx)
                    if fresh == old[i] || fresh.XmuxConn == old[i].XmuxConn || fresh.XmuxConn.IsClosed() {
                        t.Fatalf("cycle %d pool %d: stale client reused", cycle, i)
                    }
                }
            }
            if err := client.Close(); err != nil { t.Fatal(err) }
        })
    }
}

func TestNieFiggerXHTTPHandoverRetiresBusyPool(t *testing.T) {
    ctx := context.Background()
    manager := nfTestXmuxManager()
    old := manager.GetXmuxClient(ctx)
    old.AddOpenUsage(1)
    old.AddOpenUsage(1)
    manager.Close()
    if old.XmuxConn.IsClosed() { t.Fatal("active transport closed before release") }
    fresh := manager.GetXmuxClient(ctx)
    if fresh == old || fresh.XmuxConn == old.XmuxConn || fresh.XmuxConn.IsClosed() {
        t.Fatal("retired active transport was reused")
    }
    old.AddOpenUsage(-1)
    if old.XmuxConn.IsClosed() { t.Fatal("closed with a remaining user") }
    old.AddOpenUsage(-1)
    if got := old.XmuxConn.(*nfTestXmuxConn).closes.Load(); got != 1 {
        t.Fatalf("retired transport close count %d, want 1", got)
    }
    if fresh.XmuxConn.IsClosed() { t.Fatal("old release closed new transport") }
    manager.Close()
    if !fresh.XmuxConn.IsClosed() { t.Fatal("fresh transport not closed") }
}

type nfTestRoundTripper func(*http.Request) (*http.Response, error)
func (f nfTestRoundTripper) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func nfTestStreamDialer(f nfTestRoundTripper) *DefaultDialerClient {
    return &DefaultDialerClient{
        options: &option.V2RayXHTTPBaseOptions{},
        client: &http.Client{Transport: f},
        httpVersion: "2",
    }
}

func TestNieFiggerXHTTPHandoverDialCancellation(t *testing.T) {
    entered := make(chan struct{})
    finished := make(chan struct{})
    dialer := nfTestStreamDialer(func(r *http.Request) (*http.Response, error) {
        close(entered)
        defer close(finished)
        <-r.Context().Done()
        return nil, r.Context().Err()
    })
    ctx, cancel := context.WithCancel(context.Background())
    defer cancel()
    result := make(chan error, 1)
    go func() {
        _, _, _, err := dialer.OpenStream(ctx, "https://example.invalid/", "", nil, true)
        result <- err
    }()
    select { case <-entered: case <-time.After(2*time.Second): t.Fatal("request did not start") }
    cancel()
    select {
    case err := <-result:
        if !errors.Is(err, context.Canceled) { t.Fatalf("dial error: %v", err) }
    case <-time.After(2*time.Second): t.Fatal("canceled dial remained blocked")
    }
    select { case <-finished: case <-time.After(2*time.Second): t.Fatal("request did not cancel") }
}

func TestNieFiggerXHTTPHandoverAcquisitionLifetime(t *testing.T) {
    left, right := net.Pipe()
    defer left.Close()
    defer right.Close()
    requestCtx := make(chan context.Context, 1)
    dialer := nfTestStreamDialer(func(r *http.Request) (*http.Response, error) {
        trace := httptrace.ContextClientTrace(r.Context())
        trace.GotConn(httptrace.GotConnInfo{Conn: left})
        // Multiple callbacks must not block or mutate a returned result.
        trace.GotConn(httptrace.GotConnInfo{Conn: right})
        requestCtx <- r.Context()
        return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader("ok")), Header: make(http.Header)}, nil
    })
    ctx, cancel := context.WithCancel(context.Background())
    defer cancel()
    stream, _, _, err := dialer.OpenStream(ctx, "https://example.invalid/", "", nil, false)
    if err != nil { t.Fatal(err) }
    defer stream.Close()
    active := <-requestCtx
    cancel()
    if active.Err() != nil { t.Fatal("dial cancellation terminated acquired stream") }
    stream.Close()
    if active.Err() == nil { t.Fatal("stream close did not cancel request") }
}

func TestNieFiggerXHTTPHandoverEarlyFailure(t *testing.T) {
    failure := errors.New("test acquisition failure")
    dialer := nfTestStreamDialer(func(*http.Request) (*http.Response, error) {
        return nil, failure
    })
    stream, _, _, err := dialer.OpenStream(context.Background(), "https://example.invalid/", "", nil, true)
    if stream != nil || !errors.Is(err, failure) { t.Fatalf("early failure: %v", err) }
}

func TestNieFiggerXHTTPHandoverRetiredTransportImmutable(t *testing.T) {
    transport := &http.Transport{}
    dialer := &DefaultDialerClient{client: &http.Client{Transport: transport}}
    dialer.Close()
    if !dialer.IsClosed() || dialer.client.Transport != transport {
        t.Fatal("retired client changed its published transport")
    }
    _, _, _, err := dialer.OpenStream(context.Background(), "https://example.invalid/", "", nil, false)
    if !errors.Is(err, net.ErrClosed) { t.Fatalf("retired stream admission: %v", err) }
}
