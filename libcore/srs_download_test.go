package libcore

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestSrsDownloadBoundsAndHTTP(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/ok":
			fmt.Fprint(w, "1234")
		case "/large":
			fmt.Fprint(w, "12345")
		case "/chunked":
			w.(http.Flusher).Flush()
			fmt.Fprint(w, "12345")
		case "/partial":
			w.Header().Set("Content-Length", "4")
			fmt.Fprint(w, "12")
		case "/empty":
			return
		case "/redirect":
			http.Redirect(w, r, "/ok", http.StatusFound)
		case "/downgrade":
			http.Redirect(w, r, "http://example.invalid/file", http.StatusFound)
		case "/loop":
			http.Redirect(w, r, "/loop", http.StatusFound)
		default:
			http.Error(w, "not found", http.StatusNotFound)
		}
	}))
	defer server.Close()
	client := server.Client()
	client.CheckRedirect = srsRedirect
	for _, tc := range []struct{ path string; ok bool }{
		{"/ok",true}, {"/redirect",true}, {"/large",false},
		{"/chunked",false}, {"/partial",false}, {"/empty",false},
		{"/downgrade",false}, {"/loop",false}, {"/404",false},
	} {
		t.Run(tc.path, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "stage")
			if err := os.WriteFile(path, nil, 0600); err != nil { t.Fatal(err) }
			err := downloadSrs(context.Background(), client, server.URL+tc.path, path, 4)
			if (err == nil) != tc.ok { t.Fatalf("unexpected result: %v", err) }
			data, err := os.ReadFile(path)
			if err != nil || len(data) > 4 { t.Fatalf("invalid staged size: %d, %v", len(data), err) }
			if tc.ok && string(data) != "1234" { t.Fatalf("unexpected contents: %q", data) }
		})
	}
}

func TestSrsDownloadCancellation(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	}))
	defer server.Close()
	path := filepath.Join(t.TempDir(), "stage")
	if err := os.WriteFile(path, nil, 0600); err != nil { t.Fatal(err) }
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	if err := downloadSrs(ctx, server.Client(), server.URL, path, 4); err == nil {
		t.Fatal("cancelled transfer succeeded")
	}
}
