# manz: 翻译英文 man 页，并在翻译失败时显示原文。
manz() {
    local update=0 a page msg translated tr_status
    local -a files args
    for a in "$@"; do
        case "$a" in
            -u|--update) update=1 ;;
            *) files+=("$a") ;;
        esac
    done
    page="$(man "${files[@]}" 2>/dev/null)"
    if [[ -z "$page" ]]; then
        print -u2 "manz: 没有找到 '${files[*]}' 的 man 页"
        return 1
    fi
    if printf '%s' "$page" | grep -qP '[\x{4e00}-\x{9fff}]'; then
        printf '%s\n' "$page" | batcat --paging=always --style=plain --wrap=character -l txt
        return $?
    fi
    msg="$(mktemp)"
    translated="$(mktemp)"
    args=(--layout --to zh)
    ((update)) && args+=(-u)
    printf '%s\n' "$page" | dtr "${args[@]}" >"$translated" 2>"$msg"
    tr_status=$?
    if ((tr_status != 0)); then
        print -u2 "manz: 翻译失败，显示原始 man 页"
        cat "$msg" >&2
        printf '%s\n' "$page" | batcat --paging=always --style=plain --wrap=character -l txt
    else
        cat "$translated" | batcat --paging=always --style=plain --wrap=character -l txt
        [[ -s "$msg" ]] && grep -E '缓存|离线' "$msg" >&2
    fi
    rm -f "$msg" "$translated"
}
