package libcore

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestBoundedRaceCancelsAndJoinsLoser(t *testing.T) {
	started := make(chan struct{})
	exited := make(chan struct{})
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	winner := &boundedHTTPResult{content: []byte("complete")}
	got, err := raceBoundedHTTP(ctx, []boundedHTTPAttempt{
		func(ctx context.Context) (*boundedHTTPResult, error) {
			close(started)
			<-ctx.Done()
			close(exited)
			return nil, ctx.Err()
		},
		func(ctx context.Context) (*boundedHTTPResult, error) {
			select {
			case <-started:
				return winner, nil
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		},
	})
	if err != nil || got != winner { t.Fatalf("winner=%v err=%v", got, err) }
	select {
	case <-exited:
	default: t.Fatal("loser did not exit before return")
	}
}

func TestBoundedRaceParentCancellationAndTimeout(t *testing.T) {
	for _, timeout := range []bool{false,true} {
		ctx, cancel := context.WithCancel(context.Background())
		if timeout {
			cancel()
			ctx, cancel = context.WithTimeout(context.Background(), 200*time.Millisecond)
		}
		started := make(chan struct{})
		exited := make(chan struct{})
		if !timeout {
			go func() { <-started; cancel() }()
		}
		got, err := raceBoundedHTTP(ctx, []boundedHTTPAttempt{
			func(ctx context.Context) (*boundedHTTPResult, error) {
				close(started)
				<-ctx.Done()
				close(exited)
				return nil, ctx.Err()
			},
		})
		cancel()
		want := context.Canceled
		if timeout { want = context.DeadlineExceeded }
		if got != nil || !errors.Is(err,want) { t.Fatalf("timeout=%v err=%v",timeout,err) }
		select {
		case <-exited:
		default: t.Fatal("worker not joined")
		}
	}
}

func TestBoundedRaceErrorsAndRedaction(t *testing.T) {
	fail := func(err error) boundedHTTPAttempt {
		return func(context.Context) (*boundedHTTPResult,error) { return nil,err }
	}
	for _, tc := range []struct{ a,b,want error }{
		{boundedHTTPStatus(403),boundedHTTPStatus(403),boundedHTTPStatus(403)},
		{boundedHTTPStatus(403),boundedHTTPStatus(500),errBoundedHTTPFailed},
		{errors.New("https://example.org/secret"),errHTTPResponseTooLarge,errHTTPResponseTooLarge},
		{errors.New("fixture-secret"),errors.New("fixture-secret"),errBoundedHTTPFailed},
	} {
		result,err := raceBoundedHTTP(context.Background(),[]boundedHTTPAttempt{fail(tc.a),fail(tc.b)})
		if result!=nil || !errors.Is(err,tc.want) { t.Fatalf("err=%v want=%v",err,tc.want) }
	}
	if strings.Contains(redactBoundedHTTPError(errors.New("fixture-secret")).Error(),"secret") {
		t.Fatal("unredacted transport error")
	}
}

func TestBoundedHTTPResultClosesErrorWithoutReading(t *testing.T) {
	body := &countedResponseBody{Reader:strings.NewReader("fixture-secret")}
	req,_ := http.NewRequest(http.MethodGet,"https://example.org/fixture",nil)
	result,err := finishBoundedHTTP(func(*http.Request)(*http.Response,error){
		return &http.Response{StatusCode:403,Body:body},nil
	},req,8)
	if result!=nil || !errors.Is(err,boundedHTTPStatus(403)) || body.read!=0 || !body.closed {
		t.Fatal("error body was read or not closed")
	}
}

func TestBoundedHTTPResultCancellationDuringBody(t *testing.T) {
	started := make(chan struct{})
	done := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
		defer close(done)
		w.WriteHeader(http.StatusOK)
		_,_ = io.WriteString(w,"partial")
		w.(http.Flusher).Flush()
		close(started)
		<-r.Context().Done()
	}))
	defer server.Close()
	ctx,cancel := context.WithTimeout(context.Background(),2*time.Second)
	defer cancel()
	go func(){ select { case <-started: cancel(); case <-ctx.Done(): } }()
	req,_ := http.NewRequestWithContext(ctx,http.MethodGet,server.URL,nil)
	got,err := finishBoundedHTTP(server.Client().Do,req,1024)
	if got!=nil || err==nil { t.Fatal("partial body accepted") }
	select { case <-done: case <-time.After(2*time.Second): t.Fatal("server request not canceled") }
}

func TestBoundedHTTPResultKeepsHeadersAndCompleteBody(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
		w.Header().Set("Profile-Title","fixture")
		_,_ = io.WriteString(w,"complete")
	}))
	defer server.Close()
	req,_ := http.NewRequest(http.MethodGet,server.URL,nil)
	got,err := finishBoundedHTTP(server.Client().Do,req,8)
	if err!=nil || string(got.content)!="complete" || got.response.Header.Get("Profile-Title")!="fixture" ||
		got.response.Body!=http.NoBody || got.response.Request!=nil { t.Fatalf("invalid detached result: %v",err) }
}
