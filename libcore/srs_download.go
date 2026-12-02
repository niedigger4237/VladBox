package libcore

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"time"

	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/protocol/socks"
	"github.com/sagernet/sing/protocol/socks/socks5"
)

const srsDownloadLimit int64 = 32 * 1024 * 1024

// A one-shot download owns its cancellation context. No shared HTTP state.
type SrsDownload struct {
	ctx context.Context
	cancel context.CancelFunc
}

func NewSrsDownload() *SrsDownload {
	ctx, cancel := context.WithCancel(context.Background())
	return &SrsDownload{ctx: ctx, cancel: cancel}
}

func (d *SrsDownload) Cancel() { d.cancel() }

func validSrsDownloadURL(u *url.URL) bool {
	return u != nil && u.Scheme == "https" && u.Hostname() != "" &&
		u.User == nil && u.Fragment == ""
}

func srsRedirect(req *http.Request, via []*http.Request) error {
	if len(via) > 5 || !validSrsDownloadURL(req.URL) {
		return errors.New("SRS redirect refused")
	}
	return nil
}

// Preserve the existing loopback SOCKS-first behavior when no listener is
// available. Once a proxy accepts the connection, do not bypass a rejection.
func srsDial(ctx context.Context, network, addr string, port int32) (net.Conn, error) {
	dialer := net.Dialer{Timeout: 10 * time.Second}
	if port > 0 && port <= 65535 {
		proxy, err := dialer.DialContext(ctx, "tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(int(port))))
		if err == nil {
			deadline := time.Now().Add(10 * time.Second)
			if end, ok := ctx.Deadline(); ok && end.Before(deadline) { deadline = end }
			_ = proxy.SetDeadline(deadline)
			stop := context.AfterFunc(ctx, func() { _ = proxy.Close() })
			_, err = socks.ClientHandshake5(proxy, socks5.CommandConnect, metadata.ParseSocksaddr(addr), "", "")
			stopped := stop()
			if err != nil || !stopped || ctx.Err() != nil {
				_ = proxy.Close()
				return nil, errors.New("SRS SOCKS connection failed")
			}
			if err = proxy.SetDeadline(time.Time{}); err != nil {
				_ = proxy.Close()
				return nil, err
			}
			return proxy, nil
		}
		if ctx.Err() != nil { return nil, ctx.Err() }
	}
	return dialer.DialContext(ctx, network, addr)
}

func (d *SrsDownload) Download(link, path string, port int32) error {
	defer d.cancel()
	ctx, cancel := context.WithTimeout(d.ctx, 60*time.Second)
	defer cancel()
	transport := &http.Transport{
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return srsDial(ctx, network, addr, port)
		},
		ForceAttemptHTTP2: true,
		TLSHandshakeTimeout: 10*time.Second,
		ResponseHeaderTimeout: 15*time.Second,
		DisableCompression: true,
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport, Timeout: 60*time.Second, CheckRedirect: srsRedirect}
	return downloadSrs(ctx, client, link, path, srsDownloadLimit)
}

func downloadSrs(ctx context.Context, client *http.Client, link, path string, limit int64) error {
	u, err := url.Parse(link)
	if err != nil || !validSrsDownloadURL(u) { return errors.New("Invalid HTTPS SRS source") }
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil { return errors.New("Invalid SRS request") }
	req.Header.Set("Accept-Encoding", "identity")
	response, err := client.Do(req)
	if err != nil {
		if ctx.Err() != nil { return ctx.Err() }
		return errors.New("SRS HTTPS request failed")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK { return fmt.Errorf("SRS HTTP status %d", response.StatusCode) }
	if response.ContentLength > limit { return errors.New("SRS exceeds download size limit") }
	if encoding := response.Header.Get("Content-Encoding"); encoding != "" && encoding != "identity" {
		return errors.New("Unexpected SRS HTTP content encoding")
	}
	// The caller creates a private staged file and removes it on every exit.
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_TRUNC, 0600)
	if err != nil { return errors.New("Cannot open staged SRS file") }
	defer file.Close()
	n, err := io.Copy(file, io.LimitReader(response.Body, limit))
	if err != nil { return errors.New("SRS download interrupted") }
	if n == limit {
		var extra [1]byte
		count, readErr := io.ReadFull(response.Body, extra[:])
		if count != 0 || readErr != io.EOF { return errors.New("SRS exceeds download size limit") }
	}
	if n == 0 || (response.ContentLength >= 0 && n != response.ContentLength) {
		return errors.New("Incomplete SRS download")
	}
	if err = ctx.Err(); err != nil { return err }
	return file.Close()
}
