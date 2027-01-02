package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestChunksEnforceLimit(t *testing.T) {
	input := strings.Repeat("A", 2500) + "\n\n" + strings.Repeat("B", 400)
	parts := prepareDocument(input, 1200, false).parts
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
	got, err := tr.request(context.Background(), "hello", "zh", "", false, false)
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
	_, err := tr.request(context.Background(), "hello", "zh", "", false, false)
	if err == nil || calls != 1 {
		t.Fatalf("err=%v calls=%d", err, calls)
	}
}

func TestOfflineFallback(t *testing.T) {
	dir := t.TempDir()
	tool := filepath.Join(dir, "sdcv")
	if err := os.WriteFile(tool, []byte(`#!/bin/sh
echo '[{"word":"hello","definition":"interj. 你好"}]'
`), 0755); err != nil {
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

func TestWorkerCount(t *testing.T) {
	for _, tc := range []struct{ total, requested, want int }{
		{1, 0, 1}, {10, 0, 1}, {11, 0, 2}, {100, 0, 2},
		{12, 1, 1}, {12, 5, 5}, {3, 5, 3},
	} {
		if got := workerCount(tc.total, tc.requested); got != tc.want {
			t.Errorf("workerCount(%d, %d) = %d, want %d", tc.total, tc.requested, got, tc.want)
		}
	}
}

func TestTranslatePartsAdaptiveAndOrdered(t *testing.T) {
	var active, peak atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		current := active.Add(1)
		defer active.Add(-1)
		for old := peak.Load(); current > old; old = peak.Load() {
			if peak.CompareAndSwap(old, current) {
				break
			}
		}
		var body struct {
			Messages []struct {
				Content string `json:"content"`
			} `json:"messages"`
		}
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			t.Error(err)
			return
		}
		index, _ := strconv.Atoi(body.Messages[1].Content)
		if index%3 == 0 {
			time.Sleep(50 * time.Millisecond)
		} else {
			time.Sleep(15 * time.Millisecond)
		}
		_, _ = fmt.Fprintf(w, `{"choices":[{"message":{"content":%q}}]}`, "译"+body.Messages[1].Content)
	}))
	defer server.Close()
	tr := newTranslator(config{Key: "test-key", Model: defaultModel})
	tr.client, tr.endpoint = server.Client(), server.URL
	parts := make([]string, 25)
	for i := range parts {
		parts[i] = strconv.Itoa(i)
	}
	got, offlineUsed, err := translateParts(context.Background(), tr, parts, "zh", "", false, "deepseek", 0, nil)
	if err != nil || offlineUsed {
		t.Fatalf("err=%v offline=%v", err, offlineUsed)
	}
	for i := range parts {
		if got[i] != "译"+parts[i] {
			t.Fatalf("part %d: %q", i, got[i])
		}
	}
	if peak.Load() < 3 || peak.Load() > 5 {
		t.Fatalf("peak concurrency=%d", peak.Load())
	}
}

func TestTranslatePartsFailureReturnsNoPartialResult(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		if body.Messages[1].Content == "3" {
			http.Error(w, `{"error":{"message":"bad key"}}`, http.StatusUnauthorized)
			return
		}
		time.Sleep(30 * time.Millisecond)
		_, _ = w.Write([]byte(`{"choices":[{"message":{"content":"ok"}}]}`))
	}))
	defer server.Close()
	tr := newTranslator(config{Key: "test-key", Model: defaultModel})
	tr.client, tr.endpoint = server.Client(), server.URL
	parts := []string{"0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11"}
	got, _, err := translateParts(context.Background(), tr, parts, "zh", "", false, "deepseek", 4, nil)
	if err == nil || !strings.Contains(err.Error(), "第 4/12 块失败") || got != nil {
		t.Fatalf("got=%v err=%v", got, err)
	}
}

func TestManualReflow(t *testing.T) {
	input := "DASH(1)    General Commands Manual    DASH(1)\n\nDESCRIPTION\n       This shell is not a clone (see ksh(1)).   Only fea‐\n       tures designated by POSIX are used here.\n\n             ENV=$HOME/.shinit; export ENV"
	doc := prepareDocument(input, 1200, false)
	if !strings.Contains(doc.parts[0], "Only features") {
		t.Fatal(doc.parts)
	}
	got := doc.join([]string{"DASH(1)\n\n描述\n\n只使用 POSIX 指定的特性。\n\nENV=$HOME/.shinit; export ENV"}, "zh")
	if !strings.HasSuffix(got, "\n\n             ENV=$HOME/.shinit; export ENV") {
		t.Fatal(got)
	}
	if prepareDocument("Ordinary text\n\n"+input, 1200, false).formatted {
		t.Fatal("misclassified ordinary text")
	}
}

func TestLayoutBoundaries(t *testing.T) {
	doc := prepareDocument("This is the first sentence. This is the second sentence.\n\nNext.", 40, true)
	if len(doc.parts) != 2 || doc.parts[0] != "This is the first sentence." {
		t.Fatal(doc.parts)
	}
	if got := doc.join([]string{"第一句。", "第二句。\n\n下段。"}, "zh"); got != "第一句。第二句。\n\n下段。" {
		t.Fatal(got)
	}
	input := "    echo first command\n    echo second command"
	code := prepareDocument(input, 30, true)
	if got := code.join(code.parts, "en"); got != input {
		t.Fatalf("%q", got)
	}
}
