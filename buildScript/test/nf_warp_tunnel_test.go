// Synthetic, in-process peers only. All outer packets go to the loopback responder.
package integration

import (
	"bufio"
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	enc "encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/boxapi"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
	wg "github.com/sagernet/sing-box/transport/wireguard"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/buf"
	"github.com/sagernet/sing/common/json"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/wireguard-go/conn"
	"github.com/sagernet/wireguard-go/device"
)

type warpResponder struct {
	tlsConfig     *tls.Config
	queries, gets atomic.Int32
}

func (r *warpResponder) JudgeFlow(_ uint8, src, dst netip.AddrPort, _ []byte) tun.FlowVerdict {
	if dst.Port() == 53 {
		return tun.FlowVerdict{Action: tun.ActionHijackDNS}
	}
	if dst.Port() == 443 {
		return tun.FlowVerdict{Action: tun.ActionAccept}
	}
	return tun.FlowVerdict{Action: tun.ActionDrop}
}

func (r *warpResponder) NewDNSPacket(p []byte, src, dst M.Socksaddr, w N.PacketWriter) {
	q := new(dns.Msg)
	if q.Unpack(p) != nil || len(q.Question) != 1 || q.Question[0].Name != "example.com." {
		return
	}
	a := new(dns.Msg).SetReply(q)
	if q.Question[0].Qtype == dns.TypeA {
		a.Answer = []dns.RR{&dns.A{Hdr: dns.RR_Header{Name: q.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 30}, A: net.IPv4(192, 0, 2, 53)}}
	}
	payload, err := a.Pack()
	if err != nil {
		return
	}
	r.queries.Add(1)
	_ = w.WritePacket(buf.As(payload), dst)
}

func (r *warpResponder) NewPacketConnectionEx(_ context.Context, c N.PacketConn, _, _ M.Socksaddr, onClose N.CloseHandlerFunc) {
	c.Close()
	if onClose != nil {
		onClose(nil)
	}
}

func (r *warpResponder) NewConnectionEx(_ context.Context, c net.Conn, _, dst M.Socksaddr, onClose N.CloseHandlerFunc) {
	if onClose != nil {
		defer onClose(nil)
	}
	defer c.Close()
	if dst.Addr.String() != "192.0.2.53" {
		return
	}
	c.SetDeadline(time.Now().Add(4 * time.Second))
	session := tls.Server(c, r.tlsConfig)
	defer session.Close()
	req, err := http.ReadRequest(bufio.NewReader(session))
	if err != nil {
		return
	}
	defer req.Body.Close()
	if req.Method != "GET" || req.Host != "example.com" || req.URL.Path != "/generate_204" {
		return
	}
	r.gets.Add(1)
	io.WriteString(session, "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
}

func sampleWarpResources(t *testing.T, phase string) {
	f, err := os.ReadDir("/proc/self/fd")
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("phase=%s goroutines=%d fd=%d", phase, runtime.NumGoroutine(), len(f))
}

// Keep the generated headers and signatures. Replace the public server
// and its key with a local WireGuard peer. The only DNS server inside
// the tunnel answers example.com with its in-stack test HTTPS address.
// The HTTP client is the same one libcore.UrlTest uses for a BoxInstance.
func TestWG155Tunnel(t *testing.T) {
	cert := httptest.NewTLSServer(http.NotFoundHandler())
	roots := x509.NewCertPool()
	roots.AddCert(cert.Certificate())
	cfg := cert.TLS.Clone()
	cert.Close()
	sampleWarpResources(t, "start")
	var names []string
	for i := 1; i <= 16; i++ {
		names = append(names, fmt.Sprintf("adaptive-%d", i))
	}
	for _, name := range append(names, "manual-sip", "awg1", "plain") {
		t.Run(name, func(t *testing.T) {
			data, err := os.ReadFile(filepath.Join(os.Getenv("NF_WARP_FIXTURES"), name+".json"))
			if err != nil {
				t.Fatal(err)
			}
			var v map[string]any
			if err = enc.Unmarshal(data, &v); err != nil {
				t.Fatal(err)
			}
			endpoint := v["endpoints"].([]any)[0].(map[string]any)
			peers := endpoint["peers"].([]any)
			if len(peers) != 1 || endpoint["type"] != "wireguard" || endpoint["tag"] != "proxy" {
				t.Fatal("expected a single WireGuard peer")
			}
			peer := peers[0].(map[string]any)
			private, err := base64.StdEncoding.DecodeString(endpoint["private_key"].(string))
			if err != nil {
				t.Fatal(err)
			}
			client, err := ecdh.X25519().NewPrivateKey(private)
			if err != nil {
				t.Fatal(err)
			}
			key, err := ecdh.X25519().GenerateKey(rand.Reader)
			if err != nil {
				t.Fatal(err)
			}
			r := &warpResponder{tlsConfig: cfg}
			dev, err := wg.NewDevice(wg.DeviceOptions{
				Context: t.Context(), Handler: r, MTU: 1280, UDPTimeout: time.Second,
				Address: []netip.Prefix{netip.MustParsePrefix("192.0.2.53/32")},
			})
			if err != nil {
				t.Fatal(err)
			}
			server := device.NewDevice(t.Context(), dev, conn.NewStdNetBind(nil), device.NewLogger(device.LogLevelSilent, ""), 1, 0, true)
			defer server.Close()
			if values, ok := peer["reserved"].([]any); ok {
				var reserved [3]byte
				if len(values) != 3 {
					t.Fatal("reserved length")
				}
				for i, n := range values {
					reserved[i] = byte(n.(float64))
				}
				server.SetNieFiggerReserved(reserved)
			}
			if err = dev.Start(); err != nil {
				t.Fatal(err)
			}
			if err = server.IpcSet(fmt.Sprintf("private_key=%x\npublic_key=%x\nallowed_ip=192.0.2.2/32\n", key.Bytes(), client.PublicKey().Bytes())); err != nil {
				t.Fatal("server peer")
			}
			if err = server.Up(); err != nil {
				t.Fatal(err)
			}
			dump, err := server.IpcGet()
			if err != nil {
				t.Fatal("listen port")
			}
			var port int
			for line := range strings.SplitSeq(dump, "\n") {
				if s, ok := strings.CutPrefix(line, "listen_port="); ok {
					port, _ = strconv.Atoi(s)
				}
			}
			if port < 1 {
				t.Fatal("no listener")
			}
			peer["address"] = "127.0.0.1"
			peer["port"] = port
			peer["public_key"] = base64.StdEncoding.EncodeToString(key.PublicKey().Bytes())
			if _, ok := v["dns"]; !ok {
				if name != "plain" && name != "awg1" {
					t.Fatal("missing DNS detour")
				}
				var resolver any
				if err = enc.Unmarshal([]byte(`{"servers":[{"type":"udp","tag":"dns","server":"192.0.2.53","server_port":53,"detour":"proxy"}],"final":"dns"}`), &resolver); err != nil {
					t.Fatal(err)
				}
				v["dns"] = resolver
			}
			for _, rr := range v["dns"].(map[string]any)["servers"].([]any) {
				resolver := rr.(map[string]any)
				if resolver["detour"] != "proxy" {
					t.Fatal("DNS detour")
				}
				resolver["server"] = "192.0.2.53"
			}
			v["log"] = map[string]any{"disabled": true}
			raw, err := enc.Marshal(v)
			if err != nil {
				t.Fatal(err)
			}
			ctx := include.Context(t.Context())
			var opts option.Options
			if err = json.UnmarshalContext(ctx, raw, &opts); err != nil {
				t.Fatal("decode")
			}
			b, err := box.New(box.Options{Context: ctx, Options: opts})
			if err != nil {
				t.Fatal("instance")
			}
			defer b.Close()
			if err = b.Start(); err != nil {
				t.Fatal("start")
			}
			if b.Outbound().Default().Tag() != "proxy" {
				t.Fatal("default")
			}
			hc := boxapi.CreateProxyHttpClient(b, nil)
			defer hc.CloseIdleConnections()
			hc.Timeout = 5 * time.Second
			hc.Transport.(*http.Transport).TLSClientConfig = &tls.Config{RootCAs: roots}
			hc.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
			resp, err := hc.Get("https://example.com/generate_204")
			if err != nil {
				t.Fatalf("DNS=%d HTTP=%d err=%v", r.queries.Load(), r.gets.Load(), err)
			}
			defer resp.Body.Close()
			if resp.StatusCode != 204 || r.gets.Load() != 1 || r.queries.Load() < 1 {
				t.Fatal("missing tunnel traffic")
			}
			t.Logf("DNS=%d HTTPS=%d status=%d", r.queries.Load(), r.gets.Load(), resp.StatusCode)
		})
	}
	time.Sleep(500 * time.Millisecond)
	sampleWarpResources(t, "done")
}
