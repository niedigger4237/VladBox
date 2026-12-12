package libcore

import (
	"compress/gzip"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

type countedResponseBody struct {
	io.Reader
	read int
	closed bool
}
func (b *countedResponseBody) Read(p []byte) (int,error) {
	n,err := b.Reader.Read(p)
	b.read += n
	return n,err
}
func (b *countedResponseBody) Close() error { b.closed = true; return nil }

func TestBoundedHTTPBodyContentLengthAndUnknownLength(t *testing.T) {
	for _, tc := range []struct { size int; length int64; wantErr bool; read int }{
		{8,8,false,8}, {9,9,true,0}, {8,-1,false,8}, {100,-1,true,9},
	} {
		body := &countedResponseBody{Reader:strings.NewReader(strings.Repeat("a",tc.size))}
		content, err := readBoundedHTTPBody(&http.Response{Body:body,ContentLength:tc.length},8)
		if errors.Is(err,errHTTPResponseTooLarge)!=tc.wantErr || body.read!=tc.read || !body.closed {
			t.Fatalf("case %+v: err=%v read=%d closed=%v",tc,err,body.read,body.closed)
		}
		if tc.wantErr && content!=nil { t.Fatal("partial content returned") }
		if !tc.wantErr && (err!=nil || len(content)!=tc.size) { t.Fatal("valid body rejected") }
	}
}

func TestBoundedHTTPBodyChunkedAndGzip(t *testing.T) {
	for _, compressed := range []bool{false,true} {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request) {
			if compressed {
				w.Header().Set("Content-Encoding","gzip")
				g := gzip.NewWriter(w)
				defer g.Close()
				_,_ = io.WriteString(g,strings.Repeat("x",4096))
			} else {
				w.WriteHeader(http.StatusOK)
				w.(http.Flusher).Flush()
				_,_ = io.WriteString(w,strings.Repeat("x",4096))
			}
		}))
		resp,err := srv.Client().Get(srv.URL)
		if err!=nil { srv.Close(); t.Fatal(err) }
		content,err := readBoundedHTTPBody(resp,128)
		srv.Close()
		if !errors.Is(err,errHTTPResponseTooLarge) || content!=nil { t.Fatalf("compressed=%v err=%v",compressed,err) }
	}
}

func TestBoundedHTTPBodyInterruptedReadDoesNotReturnPartial(t *testing.T) {
	body := &countedResponseBody{Reader:io.MultiReader(strings.NewReader("abc"), errorReader{})}
	content,err := readBoundedHTTPBody(&http.Response{Body:body,ContentLength:-1},8)
	if err==nil || content!=nil || !body.closed { t.Fatal("interrupted body accepted") }
}
type errorReader struct{}
func (errorReader) Read([]byte)(int,error){return 0,io.ErrUnexpectedEOF}
