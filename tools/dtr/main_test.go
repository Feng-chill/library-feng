package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestChunksEnforceLimit(t *testing.T) {
	input := strings.Repeat("A", 2500) + "\n\n" + strings.Repeat("B", 400)
	parts := chunks(input, 1200)
	if len(parts) < 3 {
		t.Fatalf("got %d parts", len(parts))
	}
	for _, part := range parts {
		if len([]rune(part)) > 1200 {
			t.Fatalf("oversized part: %d", len([]rune(part)))
		}
	}
}

func TestRequestModeTemperatureAndRetry(t *testing.T) {
	calls := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		if r.Header.Get("Authorization") != "Bearer test-key" {
			t.Error("missing authorization")
		}
		var body map[string]any
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			t.Error(err)
		}
		thinking := body["thinking"].(map[string]any)
		if thinking["type"] != "disabled" {
			t.Errorf("thinking=%v", thinking)
		}
		if body["temperature"] != float64(1.3) {
			t.Errorf("temperature=%v", body["temperature"])
		}
		if calls == 1 {
			http.Error(w, `{"error":{"message":"busy"}}`, http.StatusServiceUnavailable)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"choices":[{"message":{"content":"你好"}}]}`))
	}))
	defer server.Close()
	tr := newTranslator(config{Key: "test-key", Model: defaultModel})
	tr.client = server.Client()
	tr.endpoint = server.URL
	got, err := tr.request(context.Background(), "hello", "zh", "", false)
	if err != nil || got != "你好" || calls != 2 {
		t.Fatalf("got=%q err=%v calls=%d", got, err, calls)
	}
}

func TestAuthErrorDoesNotRetry(t *testing.T) {
	calls := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		http.Error(w, `{"error":{"message":"bad key"}}`, http.StatusUnauthorized)
	}))
	defer server.Close()
	tr := newTranslator(config{Key: "test-key", Model: defaultModel})
	tr.client = server.Client()
	tr.endpoint = server.URL
	_, err := tr.request(context.Background(), "hello", "zh", "", false)
	if err == nil || calls != 1 {
		t.Fatalf("err=%v calls=%d", err, calls)
	}
}

func TestOfflineFallback(t *testing.T) {
	dir := t.TempDir()
	tool := filepath.Join(dir, "sdcv")
	if err := os.WriteFile(tool, []byte("#!/bin/sh\nprintf 'interj. 你好\\n'\n"), 0755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir+":"+os.Getenv("PATH"))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "balance", http.StatusPaymentRequired)
	}))
	defer server.Close()
	tr := newTranslator(config{Key: "test-key", Model: defaultModel})
	tr.client = server.Client()
	tr.endpoint = server.URL
	got, source, err := tr.translate(context.Background(), "hello", "zh", "", false, "auto")
	if err != nil || source != "offline" || got != "interj. 你好" {
		t.Fatalf("got=%q source=%q err=%v", got, source, err)
	}
}
