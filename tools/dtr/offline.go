package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode/utf8"
)

// sdcv 即使指定 -e 仍会把 ?、* 等当成搜索表达式。
var dictionaryTerm = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9 ._+'-]*$`)

func lookup(ctx context.Context, input, dictDir string) (string, error) {
	term := strings.Join(strings.Fields(strings.ReplaceAll(input, "’", "'")), " ")
	term = strings.Trim(term, " \t\n\"'“”‘()[]{}<>.,!?:;，。！？、：；…")
	if !dictionaryTerm.MatchString(term) {
		return "", nil
	}
	lower := strings.ToLower(term)
	terms := []string{term}
	for _, candidate := range []string{lower, strings.ToUpper(lower[:1]) + lower[1:], strings.ToUpper(term)} {
		if !slices.Contains(terms, candidate) {
			terms = append(terms, candidate)
		}
	}
	args := []string{"-n", "-e", "-j"}
	if dictDir != "" {
		args = append(args, "--data-dir", dictDir)
	}
	args = append(args, "--")
	cmdCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	data, err := exec.CommandContext(cmdCtx, "sdcv", append(args, terms...)...).Output()
	if err != nil {
		return "", fmt.Errorf("离线词典调用失败: %w", err)
	}
	// 每个查询返回一个 JSON 数组，空数组就是未收录，不依赖系统提示语的语言。
	dec := json.NewDecoder(bytes.NewReader(data))
	for {
		var matches []struct{ Word, Definition string }
		err := dec.Decode(&matches)
		if err == io.EOF {
			return "", nil
		}
		if err != nil {
			return "", fmt.Errorf("离线词典输出无效: %w", err)
		}
		for _, match := range matches {
			if def := strings.TrimSpace(match.Definition); def != "" && slices.Contains(terms, match.Word) {
				return def, nil
			}
		}
	}
}

func offline(ctx context.Context, input, target, dictDir string) (string, error) {
	if target != "zh" {
		return "", errors.New("离线翻译仅支持英译中")
	}
	input = strings.TrimSpace(input)
	fields := strings.Fields(input)
	if !strings.Contains(input, "\n") && len(fields) <= 4 && utf8.RuneCountInString(input) <= 80 {
		result, err := lookup(ctx, input, dictDir)
		if result != "" || err != nil {
			return result, err
		}
		if len(fields) == 1 {
			return "", errors.New("离线词典未收录该词")
		}
	}
	root := homePath(".local", "share", "tr-sel", "offline")
	script := filepath.Join(root, "offline.py")
	if _, err := os.Stat(script); err != nil {
		return "", errors.New("未安装英译中离线模型，请运行 install-offline.sh")
	}
	cmdCtx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cmdCtx, filepath.Join(root, "venv", "bin", "python"), "-I", script)
	cmd.Stdin = strings.NewReader(input)
	data, err := cmd.Output()
	if cmdCtx.Err() != nil {
		return "", cmdCtx.Err()
	}
	if err != nil {
		var exit *exec.ExitError
		if errors.As(err, &exit) {
			lines := strings.Split(strings.TrimSpace(string(exit.Stderr)), "\n")
			return "", fmt.Errorf("离线模型调用失败: %w %s", err, lines[len(lines)-1])
		}
		return "", fmt.Errorf("离线模型调用失败: %w", err)
	}
	result := strings.TrimSpace(string(data))
	if result == "" {
		return "", errors.New("离线模型返回了空译文")
	}
	return result, nil
}
