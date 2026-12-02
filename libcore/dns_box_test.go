package libcore

import (
    "context"
    "errors"
    "sync"
    "syscall"
    "testing"

    mDNS "github.com/miekg/dns"
)

type noPhysicalDNSNetwork struct{}

func (noPhysicalDNSNetwork) Raw() bool { return true }
func (noPhysicalDNSNetwork) NetworkHandle() int64 { return 0 }
func (noPhysicalDNSNetwork) Lookup(*ExchangeContext, string, string) error { return errors.New("unexpected lookup") }
func (noPhysicalDNSNetwork) Exchange(*ExchangeContext, []byte) error { return errors.New("unexpected exchange") }

func TestPlatformDNSDoesNotQueryUnspecifiedNetwork(t *testing.T) {
    original := rawQueryFunc
    defer func() { rawQueryFunc = original }()
    called := false
    rawQueryFunc = func(int64, []byte) ([]byte, error) {
        called = true
        return nil, errors.New("unexpected default network query")
    }
    transport := &platformLocalDNSTransport{iif: noPhysicalDNSNetwork{}, raw: true}
    message := new(mDNS.Msg).SetQuestion("example.org.", mDNS.TypeA)
    if _, err := transport.Exchange(context.Background(), message); !errors.Is(err, syscall.ENETUNREACH) || called {
        t.Fatalf("expected unavailable physical network, got %v (called=%t)", err, called)
    }
}

func TestPlatformDNSLookupSuccessCompletesExchange(t *testing.T) {
    done := make(chan struct{})
    response := &ExchangeContext{done: sync.OnceFunc(func() { close(done) })}
    response.Success("192.0.2.1")
    select {
    case <-done:
    default:
        t.Fatal("successful lookup did not complete")
    }
    if len(response.addresses) != 1 || response.addresses[0].String() != "192.0.2.1" {
        t.Fatalf("unexpected addresses: %v", response.addresses)
    }
}
