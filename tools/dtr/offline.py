"""Local dtr backend. Keep llama.cpp private to this user and unload weights on idle."""

import fcntl
import http.client
import json
import os
import re
import socket
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

HY = Path(__file__).resolve().parent
MODEL = HY / "Hy-MT2-1.8B-Q6_K.gguf"
SERVER_PATH = HY / "server.path"
SOCK = HY / "llama.sock"


class LocalHTTP(http.client.HTTPConnection):
    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect(str(SOCK))


def request(route, body=None, timeout=38):
    conn = LocalHTTP("localhost", timeout=timeout)
    try:
        if body is None:
            conn.request("GET", route)
        else:
            conn.request(
                "POST",
                route,
                json.dumps(body, ensure_ascii=False).encode(),
                {"Content-Type": "application/json"},
            )
        res = conn.getresponse()
        result = json.loads(res.read())
        if res.status != 200:
            raise RuntimeError(f"HTTP {res.status}")
        return result
    finally:
        conn.close()


def ensure_server():
    if not MODEL.is_file() or not SERVER_PATH.is_file():
        raise RuntimeError("缺少模型或 llama-server 配置，请重新运行 install-offline.sh")
    server = Path(SERVER_PATH.read_text().strip())
    if not server.is_absolute() or not os.access(server, os.X_OK):
        raise RuntimeError(f"找不到可执行的 llama-server: {server}")
    if len(os.fsencode(SOCK)) >= 108:
        raise RuntimeError("用户目录路径过长，无法建立 llama-server Unix 套接字")
    with (HY / "start.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        child = None
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            try:
                if request("/health", timeout=1).get("status") == "ok":
                    return
            except (FileNotFoundError, ConnectionRefusedError):
                if child is None:
                    if SOCK.is_socket():
                        SOCK.unlink()
                    child = subprocess.Popen(
                        [
                            str(server),
                            "-m",
                            str(MODEL),
                            "--host",
                            str(SOCK),
                            "-c",
                            "4096",
                            "-np",
                            "1",
                            "--device",
                            "none",
                            "-t",
                            "6",
                            "-tb",
                            "8",
                            "--poll",
                            "0",
                            "--no-warmup",
                            "--no-ui",
                            "--no-slots",
                            "--offline",
                            "--cache-ram",
                            "0",
                            "--sleep-idle-seconds",
                            "300",
                            "--log-disable",
                        ],
                        start_new_session=True,
                        stdin=subprocess.DEVNULL,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                        cwd=HY,
                        env={
                            k: os.environ[k]
                            for k in ("PATH", "HOME", "LANG", "LC_ALL", "LD_LIBRARY_PATH")
                            if k in os.environ
                        },
                    )
            except (RuntimeError, TimeoutError, ConnectionResetError):
                pass
            if child is not None and child.poll() is not None:
                raise RuntimeError("llama-server 启动失败，请检查版本和模型文件")
            time.sleep(0.06)
        raise TimeoutError("llama-server 启动超时")


HEADINGS = {
    "NAME": "名称",
    "SYNOPSIS": "用法概要",
    "DESCRIPTION": "描述",
    "OPTIONS": "选项",
    "EXIT STATUS": "退出状态",
    "ENVIRONMENT": "环境变量",
    "FILES": "文件",
    "EXAMPLES": "示例",
    "BUGS": "已知问题",
    "AUTHORS": "作者",
    "AUTHOR": "作者",
    "SEE ALSO": "另请参阅",
    "HISTORY": "历史",
    "NOTES": "说明",
    "COPYRIGHT": "版权",
    "STANDARDS": "标准",
    "DIAGNOSTICS": "诊断信息",
    "RETURN VALUE": "返回值",
    "ERRORS": "错误",
    "VERSION": "版本",
    "REPORTING BUGS": "报告问题",
}
TERMS = {
    "shell": "shell",
    "dash": "dash",
    "grep": "grep",
    "man page": "手册页",
    "process": "进程",
    "kernel": "内核",
    "bug": "缺陷",
    "standard input": "标准输入",
    "standard output": "标准输出",
    "standard error": "标准错误",
    "exit status": "退出状态",
    "system call": "系统调用",
    "file descriptor": "文件描述符",
    "pattern": "模式",
    "least recently used": "最久未使用",
    "open file description": "打开文件描述",
}
LITERAL = re.compile(
    r"`[^`\n]+`|(?<![a-zA-Z0-9_/])(?:[0-9]+[<>]&[0-9]+|--|--?[A-Za-z0-9][A-Za-z0-9_-]*|/[A-Za-z0-9_./-]+|\$[A-Za-z_][A-Za-z0-9_]*|[A-Z][A-Z0-9_]{2,}|[a-z][a-z0-9_-]*\([1-9][a-z]*\))(?![a-zA-Z0-9_])"
)
TECH = re.compile(
    r"\b(?:computer|software|system|cache|memory|files?|kernel|commands?|shell|grep|chmod|Linux|POSIX|directories|application|server|terminal|stdin|stdout|processes)\b",
    re.IGNORECASE,
)


def complete(source, technical, tokens):
    terms = {}
    if technical:
        terms = {
            k: v
            for k, v in TERMS.items()
            if re.search(r"\b" + re.escape(k) + r"\b", source, re.IGNORECASE)
        }
    terms.update({t: t for t in tokens})
    hints = ""
    if terms:
        hints = "参考下面的翻译：\n" + "".join(f"{k} 翻译成 {v}\n" for k, v in terms.items()) + "\n"
    prompt = hints + "将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\n\n" + source
    reply = request(
        "/v1/chat/completions",
        {
            "messages": [{"role": "user", "content": prompt}],
            "temperature": 0.7,
            "top_p": 0.6,
            "top_k": 20,
            "repeat_penalty": 1.05,
            "seed": 42,
            "max_tokens": min(1024, max(96, len(source) + 64)),
        },
    )["choices"][0]
    s = reply["message"]["content"].strip()
    if reply["finish_reason"] != "stop" or not s:
        raise RuntimeError("模型输出不完整")
    return re.sub(r"(?<=[\u4e00-\u9fff]) +(?=[\u4e00-\u9fff])", "", s).replace("\n", " ")


def translate_line(line, manual):
    if not re.search("[A-Za-z]", line):
        return line
    lead = line[: len(line) - len(line.lstrip())]
    src = line.strip()
    if re.match(
        r"^(?:[$#>] |\[?[-+]\w+\]|(?:[a-z][a-z0-9.-]+ )?\[[-+A-Z]|\w+\(\d\)\s+.*\(\d\)$)", src
    ):
        return line
    if src.startswith("-"):
        left, sep, desc = re.match(r"^(.+?)(\s{2,}|$)(.*)$", src).groups()
        if not desc:
            return line
        lead += left + sep
        src = desc
    if manual:
        name = re.match(r"^([\w.+-]+(?:,\s*[\w.+-]+)*\s+--?\s+)(.*)$", src)
        if name:
            lead += name[1]
            src = name[2]
    terms = Counter(LITERAL.findall(src))
    if len(terms) > 18 or not re.search("[a-zA-Z]{2,}", LITERAL.sub("", src)):
        return line
    technical = bool(manual or TECH.search(src) or terms)
    result = complete(src, technical, terms)
    if Counter(LITERAL.findall(result)) != terms:
        # Retry with opaque identifiers. Reject any change to the protected tokens.
        if not terms or "ZXQ" in src:
            return line
        marks = {}

        def mask(m):
            key = f"ZXQ{len(marks)}QXZ"
            marks[key] = m[0]
            return key

        masked = LITERAL.sub(mask, src)
        result = complete(masked, technical, marks)
        for key, token in marks.items():
            result = result.replace(key, token)
        if Counter(LITERAL.findall(result)) != terms or "ZXQ" in result:
            return line
    return lead + result


def translate(text):
    ensure_server()
    lines = text.split("\n")
    manual = any(x.strip() in HEADINGS for x in lines) or bool(re.match(r"^\S+\(\d\)\s+", text))
    syntax = False
    output = []
    for line in lines:
        body = line.strip()
        if manual and body in HEADINGS:
            syntax = body == "SYNOPSIS"
            output.append(line.replace(body, HEADINGS[body]))
        elif syntax or not body:
            output.append(line)
        else:
            output.append(translate_line(line, manual))
    return "\n".join(output)


if __name__ == "__main__":
    try:
        print(translate(sys.stdin.read()))
    except (
        OSError,
        RuntimeError,
        ValueError,
        KeyError,
        IndexError,
        http.client.HTTPException,
    ) as exc:
        sys.exit(f"Hy-MT2: {exc}")
