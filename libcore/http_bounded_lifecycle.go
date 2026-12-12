package libcore

import (
	"context"
	"errors"
	"fmt"
	"net/http"
)

var errBoundedHTTPFailed = errors.New("HTTP subscription request failed")

type boundedHTTPStatus int

func (s boundedHTTPStatus) Error() string { return fmt.Sprintf("HTTP %d", int(s)) }

type boundedHTTPResult struct {
	response *http.Response
	content  []byte
}

type boundedHTTPAttempt func(context.Context) (*boundedHTTPResult, error)

// A result is detached from the transport. No live body, URL or request is
// retained. Non-200 responses are closed without reading their content.
func finishBoundedHTTP(do func(*http.Request) (*http.Response, error), req *http.Request, limit int64) (*boundedHTTPResult, error) {
	response, err := do(req)
	if err != nil {
		if response != nil && response.Body != nil {
			_ = response.Body.Close()
		}
		return nil, err
	}
	if response == nil || response.Body == nil {
		return nil, errBoundedHTTPFailed
	}
	if response.StatusCode != http.StatusOK {
		_ = response.Body.Close()
		return nil, boundedHTTPStatus(response.StatusCode)
	}
	content, err := readBoundedHTTPBody(response, limit)
	if err != nil {
		return nil, err
	}
	if err := req.Context().Err(); err != nil {
		return nil, err
	}
	return &boundedHTTPResult{
		response: &http.Response{StatusCode: response.StatusCode, Header: response.Header.Clone(), Body: http.NoBody},
		content: content,
	}, nil
}

// Both attempts receive a cancellable context and must release their resources
// before returning. Consume every completion; no worker can publish a late
// response after the caller has returned.
func raceBoundedHTTP(parent context.Context, attempts []boundedHTTPAttempt) (*boundedHTTPResult, error) {
	if err := parent.Err(); err != nil {
		return nil, err
	}
	if len(attempts) == 0 {
		return nil, errBoundedHTTPFailed
	}
	ctx, cancel := context.WithCancel(parent)
	defer cancel()
	type completion struct {
		result *boundedHTTPResult
		err error
	}
	completed := make(chan completion, len(attempts))
	for _, attempt := range attempts {
		go func(run boundedHTTPAttempt) {
			out := completion{err: errBoundedHTTPFailed}
			defer func() {
				if recover() != nil {
					out = completion{err: errBoundedHTTPFailed}
				}
				completed <- out
			}()
			out.result, out.err = run(ctx)
			if out.result == nil && out.err == nil {
				out.err = errBoundedHTTPFailed
			}
		}(attempt)
	}
	var winner *boundedHTTPResult
	var failures []error
	for range attempts {
		out := <-completed
		if out.err == nil && out.result != nil && winner == nil {
			winner = out.result
			cancel()
		} else if out.err != nil {
			failures = append(failures, out.err)
		}
	}
	if err := parent.Err(); err != nil {
		return nil, err
	}
	if winner != nil {
		return winner, nil
	}
	// Preserve the size error; otherwise report an HTTP status only if
	// every attempt returned that same status. Never expose URL errors.
	var status boundedHTTPStatus
	sameStatus := len(failures) > 0 && errors.As(failures[0], &status)
	for _, failure := range failures {
		if errors.Is(failure, errHTTPResponseTooLarge) {
			return nil, errHTTPResponseTooLarge
		}
		var next boundedHTTPStatus
		if !errors.As(failure, &next) || next != status {
			sameStatus = false
		}
	}
	if sameStatus {
		return nil, status
	}
	return nil, errBoundedHTTPFailed
}

func redactBoundedHTTPError(err error) error {
	var status boundedHTTPStatus
	switch {
	case errors.Is(err, errHTTPResponseTooLarge):
		return errHTTPResponseTooLarge
	case errors.Is(err, context.Canceled):
		return context.Canceled
	case errors.Is(err, context.DeadlineExceeded):
		return context.DeadlineExceeded
	case errors.As(err, &status):
		return status
	default:
		return errBoundedHTTPFailed
	}
}
