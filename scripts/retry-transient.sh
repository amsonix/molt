#!/usr/bin/env bash
# 对"瞬态"失败（网络限流 / 传输中断 / 超时）重试 N 次；其他失败立刻退出。
# 用法: retry-transient.sh <命令及参数...>
# 只在命令输出命中已知瞬态模式时才重试；真正的断言/构建失败不重试，避免掩盖问题。
set -uo pipefail

ATTEMPTS="${RETRY_ATTEMPTS:-3}"
DELAY="${RETRY_DELAY:-30}"
PATTERN='status code 429|Too Many Requests|Connection reset|Read timed out|ETIMEDOUT|Could not resolve|Could not transfer|Connection timed out'

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

for attempt in $(seq 1 "$ATTEMPTS"); do
  echo "::group::attempt ${attempt}/${ATTEMPTS}: $*"
  set +e
  "$@" 2>&1 | tee "$log"
  rc=${PIPESTATUS[0]}
  set -e
  echo "::endgroup::"
  if [ "$rc" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -lt "$ATTEMPTS" ] && grep -qiE "$PATTERN" "$log"; then
    echo "::warning::transient failure on attempt ${attempt} (rc=${rc}), retrying in ${DELAY}s"
    sleep "$DELAY"
    continue
  fi
  echo "::error::command failed (rc=${rc}) after attempt ${attempt}; not retrying (not transient or attempts exhausted)"
  exit "$rc"
done
exit 1
