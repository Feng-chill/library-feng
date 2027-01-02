#!/usr/bin/env bash
# 为当前用户安装可选的混元英译中后端，复用本机的 llama.cpp。
set -euo pipefail
if (( $# > 1 )); then
    echo "用法: $0 [Hy-MT2-1.8B-Q6_K.gguf]" >&2
    exit 2
fi
src="$(cd "$(dirname "$0")" && pwd)"
root="$HOME/.local/share/tr-sel/offline/hy-mt"
file=Hy-MT2-1.8B-Q6_K.gguf
revision=6c541cd9ceb0f6ae60efb2c29fb597a498203db1
sha256=d98fe604dec1f28f58f80d7d560f7177e584d3b8e5835862687660e5ff97cb40
server="${DTR_LLAMA_SERVER:-}"
if [[ -z "$server" && -s "$root/server.path" ]]; then
    previous="$(cat "$root/server.path")"
    if [[ -x "$previous" ]]; then server="$previous"; fi
fi
if [[ -z "$server" ]]; then
    server="$(command -v llama-server || true)"
fi
server="${server:-$HOME/apps/llama.cpp/build/bin/llama-server}"
if [[ ! -f "$server" || ! -x "$server" ]]; then
    echo '未找到 llama-server。请查看 README 的快速开始，或用 DTR_LLAMA_SERVER 指定可执行文件路径。' >&2
    exit 1
fi
server="$(realpath "$server")"
help="$("$server" --help 2>&1)"
if [[ "$help" != *"--sleep-idle-seconds"* || "$help" != *".sock"* ]]; then
    echo '请升级 llama.cpp，需支持 Unix 套接字和空闲卸载。' >&2
    exit 1
fi
/usr/bin/python3 -I -c 'import sys; assert sys.version_info >= (3, 9), "需要 Python 3.9+"'
umask 077
mkdir -p "$root"
chmod 700 "$root"
tmp="$(mktemp -d "$root/.install.XXXXXXXX")"
trap 'rm -r -- "$tmp"' EXIT

verify() {
    [[ -f "$1" ]] && [[ "$(sha256sum < "$1" | cut -d" " -f1)" == "$sha256" ]]
}

if [[ -n "${1:-}" ]]; then
    if ! verify "$1"; then
        echo '模型文件不存在或 SHA-256 校验失败。' >&2
        exit 1
    fi
    if [[ ! "$1" -ef "$root/$file" ]]; then
        cp --reflink=auto -- "$1" "$tmp/$file"
    fi
elif verify "$root/$file"; then
    echo '复用已校验的本地模型。'
else
    curl -fL --retry 3 --connect-timeout 15 \
        "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/resolve/$revision/$file" \
        -o "$tmp/$file"
fi
if [[ -f "$tmp/$file" ]]; then
    if ! verify "$tmp/$file"; then
        echo '模型 SHA-256 校验失败，未替换现有模型。' >&2
        exit 1
    fi
    mv -- "$tmp/$file" "$root/$file"
fi
printf '%s\n' "$server" > "$tmp/server.path"
install -m 600 "$src/offline.py" "$tmp/translate.py"
install -m 600 "$src/HY-MT-LICENSE" "$tmp/LICENSE.txt"
for name in server.path LICENSE.txt translate.py; do
    mv -- "$tmp/$name" "$root/$name"
done
printf 'This is an offline translation test.' | /usr/bin/python3 -I "$root/translate.py"
echo '混元英译中后端已安装。请确保已运行当前版本的 ./install.sh。'
