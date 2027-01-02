#!/usr/bin/env bash
# 为当前用户安装可选的混元英译中后端，复用本机的 llama.cpp。
set -euo pipefail
src="$(cd "$(dirname "$0")" && pwd)"
root="$HOME/.local/share/tr-sel/offline/hy-mt"
usage() {
    echo "用法: $0 [--unload-after 秒] [--exit-after 秒] [Hy-MT2-1.8B-Q6_K.gguf]"
    echo "默认空闲 120 秒卸载，1200 秒退出。--exit-after 0 表示不自动退出。"
}
unload=120
exit_after=1200
if [[ -s "$root/idle.conf" ]]; then
    read -r unload exit_after < "$root/idle.conf"
fi
model_path=""
while (( $# )); do
    case "$1" in
        --help|-h) usage; exit 0 ;;
        --unload-after|--exit-after)
            if (( $# < 2 )); then usage >&2; exit 2; fi
            if [[ "$1" == --unload-after ]]; then unload="$2"; else exit_after="$2"; fi
            shift 2 ;;
        -*) usage >&2; exit 2 ;;
        *)
            if [[ -n "$model_path" ]]; then usage >&2; exit 2; fi
            model_path="$1"
            shift ;;
    esac
done
if [[ ! "$unload" =~ ^[1-9][0-9]{0,6}$ || ! "$exit_after" =~ ^(0|[1-9][0-9]{0,6})$ ]] ||
   (( unload > 2147483 || (exit_after > 0 && exit_after < unload) )); then
    echo '时间须为整数秒，卸载时间范围 1–2147483，退出时间须不小于卸载时间或设为 0。' >&2
    exit 2
fi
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

if [[ -n "$model_path" ]]; then
    if ! verify "$model_path"; then
        echo '模型文件不存在或 SHA-256 校验失败。' >&2
        exit 1
    fi
    if [[ ! "$model_path" -ef "$root/$file" ]]; then
        cp --reflink=auto -- "$model_path" "$tmp/$file"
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
fi

printf '%s\n' "$server" > "$tmp/server.path"
printf '%s %s\n' "$unload" "$exit_after" > "$tmp/idle.conf"
install -m 600 "$src/offline.py" "$tmp/translate.py"
install -m 600 "$src/HY-MT-LICENSE" "$tmp/LICENSE.txt"

# Reinstalling changes the server's startup arguments. Stop only the validated
# local dtr process before replacing its executable path and model.
if [[ -S "$root/llama.sock" && -f "$root/server.path" ]]; then
    install -m 600 "$src/offline.py" "$root/.idle-check.py"
    /usr/bin/python3 -I "$root/.idle-check.py" --stop
    unlink "$root/.idle-check.py"
fi
if [[ -f "$tmp/$file" ]]; then mv -- "$tmp/$file" "$root/$file"; fi
for name in server.path LICENSE.txt idle.conf translate.py; do
    mv -- "$tmp/$name" "$root/$name"
done
units="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
timer=dtr-hy-idle.timer
if (( exit_after > 0 )); then
    mkdir -p "$units"
    cat > "$units/dtr-hy-idle.service" <<'UNIT'
[Unit]
Description=Stop only the idle dtr Hy-MT inference server

[Service]
Type=oneshot
ExecStart=/usr/bin/python3 -I "%h/.local/share/tr-sel/offline/hy-mt/translate.py" --stop-idle
UNIT
    cat > "$units/$timer" <<UNIT
[Unit]
Description=Exit the local dtr Hy-MT server after inactivity

[Timer]
OnActiveSec=${exit_after}s
AccuracySec=1s
RemainAfterElapse=no
UNIT
    if ! systemctl --user daemon-reload; then
        echo '未连接到 systemd 用户会话，当前只保证模型自动卸载。' >&2
    fi
else
    systemctl --user stop "$timer" 2>/dev/null || true
fi
printf 'This is an offline translation test.' | /usr/bin/python3 -I "$root/translate.py"
if (( exit_after > 0 )) && ! systemctl --user is-active --quiet "$timer"; then
    echo '自动退出定时器未启动，请检查 systemctl --user status dtr-hy-idle.timer。' >&2
fi
echo "混元已安装。空闲卸载 ${unload}s，退出 ${exit_after}s（0 表示不自动退出）。"
