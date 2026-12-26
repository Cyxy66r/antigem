package dsh

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestProviderRetryDelay(t *testing.T) {
	cases := []struct {
		in   string
		want time.Duration
	}{
		{"", 500 * time.Millisecond},
		{"0", 0},
		{"1", 1 * time.Second},
		{"2", 2 * time.Second},
		{"3", -1},
		{"10", -1},
		{"-1", 500 * time.Millisecond},
		{"invalid", 500 * time.Millisecond},
	}
	for _, tc := range cases {
		if got := providerRetryDelay(tc.in); got != tc.want {
			t.Errorf("providerRetryDelay(%q) = %v, want %v", tc.in, got, tc.want)
		}
	}
}

func TestIsRetryableStatus(t *testing.T) {
	for _, code := range []int{http.StatusTooManyRequests, http.StatusBadGateway, http.StatusServiceUnavailable, http.StatusGatewayTimeout} {
		if !isRetryableStatus(code) {
			t.Errorf("isRetryableStatus(%d) = false, want true", code)
		}
	}
	for _, code := range []int{http.StatusOK, http.StatusBadRequest, http.StatusUnauthorized, http.StatusForbidden, http.StatusNotFound, http.StatusInternalServerError} {
		if isRetryableStatus(code) {
			t.Errorf("isRetryableStatus(%d) = true, want false", code)
		}
	}
}

func TestProviderNetHint(t *testing.T) {
	cases := []struct {
		err  error
		want string
	}{
		{context.DeadlineExceeded, "Timed out"},
		{errors.New("dial tcp 127.0.0.1:3001: connection refused"), "Connection refused"},
		{errors.New("dial tcp: lookup bad.example: no such host"), "Host not found"},
		{errors.New("x509: certificate signed by unknown authority"), "TLS/certificate"},
		{errors.New("something unexpected"), "Cannot reach the server"},
	}
	for _, tc := range cases {
		if got := providerNetHint(tc.err); !strings.Contains(got, tc.want) {
			t.Errorf("providerNetHint(%v) = %q, want substring %q", tc.err, got, tc.want)
		}
	}
}

func TestDoProviderRequestWithRetry_SucceedsAfter503(t *testing.T) {
	var attempts int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n := atomic.AddInt32(&attempts, 1)
		if n == 1 {
			w.Header().Set("Retry-After", "0")
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer srv.Close()

	resp, err := doProviderRequestWithRetry(context.Background(), 1, func() (*http.Request, error) {
		return http.NewRequestWithContext(context.Background(), http.MethodGet, srv.URL, nil)
	})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("got status %d, want 200", resp.StatusCode)
	}
	if got := atomic.LoadInt32(&attempts); got != 2 {
		t.Fatalf("got %d attempts, want 2", got)
	}
}

func TestDoProviderRequestWithRetry_NoRetryOn400OrLongRetryAfter(t *testing.T) {
	t.Run("400", func(t *testing.T) {
		var attempts int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			atomic.AddInt32(&attempts, 1)
			w.WriteHeader(http.StatusBadRequest)
		}))
		defer srv.Close()

		resp, err := doProviderRequestWithRetry(context.Background(), 1, func() (*http.Request, error) {
			return http.NewRequestWithContext(context.Background(), http.MethodGet, srv.URL, nil)
		})
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		defer resp.Body.Close()
		if got := atomic.LoadInt32(&attempts); got != 1 {
			t.Fatalf("got %d attempts, want 1", got)
		}
	})

	t.Run("429_long_retry_after", func(t *testing.T) {
		var attempts int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			atomic.AddInt32(&attempts, 1)
			w.Header().Set("Retry-After", "10")
			w.WriteHeader(http.StatusTooManyRequests)
		}))
		defer srv.Close()

		resp, err := doProviderRequestWithRetry(context.Background(), 1, func() (*http.Request, error) {
			return http.NewRequestWithContext(context.Background(), http.MethodGet, srv.URL, nil)
		})
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
		defer resp.Body.Close()
		if got := atomic.LoadInt32(&attempts); got != 1 {
			t.Fatalf("got %d attempts, want 1", got)
		}
	})
}
