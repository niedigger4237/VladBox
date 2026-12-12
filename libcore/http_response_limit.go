package libcore

import (
	"errors"
	"io"
	"net/http"
)

// The fixed message crosses gomobile; never include response contents.
var errHTTPResponseTooLarge = errors.New("HTTP response exceeds size limit")

// Read at most limit+1 bytes, including transparently decompressed data.
// Never return a partial response on failure. The reader owns the body.
func readBoundedHTTPBody(response *http.Response, limit int64) ([]byte, error) {
	defer response.Body.Close()
	if limit <= 0 || limit > 64*1024*1024 {
		return nil, errors.New("invalid HTTP response limit")
	}
	if response.ContentLength > limit {
		return nil, errHTTPResponseTooLarge
	}
	content, err := io.ReadAll(io.LimitReader(response.Body, limit+1))
	if int64(len(content)) > limit {
		return nil, errHTTPResponseTooLarge
	}
	if err != nil {
		return nil, err
	}
	return content, nil
}
