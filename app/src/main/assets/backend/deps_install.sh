#!/system/bin/sh
RFS="$1"
INDEX="$2"
MARK="$3"
[ -d "$RFS" ] || { echo "STAGE:5:错误：rootfs 不存在"; exit 2; }
echo "STAGE:52:步骤4/5 准备 chroot（resolv.conf / 挂载 dev,proc,sys）"
printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > "$RFS/etc/resolv.conf" 2>/dev/null
mount /dev "$RFS/dev" 2>/dev/null
mount -t proc proc "$RFS/proc" 2>/dev/null
mount -t sysfs sys "$RFS/sys" 2>/dev/null
if [ ! -e "$RFS/dev/null" ]; then
  echo "WARN_MOUNT_DEV_FAILED"
fi
echo "STAGE:53:步骤4/5 chroot 就绪，准备安装依赖"
run_in() {
  chroot "$RFS" /usr/bin/env -i \
    PATH=/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    HOME=/root TMPDIR=/tmp \
    UV_PROJECT_ENVIRONMENT=/opt/venv \
    UV_INDEX_URL="$INDEX" UV_DEFAULT_INDEX="$INDEX" \
    UV_PYTHON_DOWNLOADS=never \
    "$@"
}
fix_editable() {
  run_in /bin/sh -c '
    SP=$(/opt/venv/bin/python -c "import site;print(site.getsitepackages()[0])")
    echo /opt/hermes > "$SP/hermes_editable.pth"
    cat > /opt/venv/bin/hermes <<"EOF"
#!/opt/venv/bin/python
import sys
from hermes_cli.main import main
if __name__ == "__main__":
    rc = main()
    if isinstance(rc, int):
        sys.exit(rc)
EOF
    chmod +x /opt/venv/bin/hermes
  '
}
# 搜索默认走 ripgrep（rg）：装进容器后 Hermes 的 search_files 会自动优先用 rg
if ! run_in /bin/sh -c 'command -v rg >/dev/null 2>&1'; then
  echo "STAGE:54:步骤4/5 安装 ripgrep（搜索加速）"
  run_in /bin/sh -c 'apk add --no-cache ripgrep 2>&1' | tail -2
fi
HB=""
count_pkgs() {
  ls -d "$RFS"/opt/venv/lib/python*/site-packages/*.dist-info 2>/dev/null | wc -l | tr -d ' '
}
pkg_beat() {
  BASE="$1"
  TOTAL="$2"
  LABEL="$3"
  [ "$TOTAL" -gt 0 ] || TOTAL=88
  (
    while :; do
      N=$(count_pkgs)
      [ -z "$N" ] && N=0
      [ "$N" -gt "$TOTAL" ] && N="$TOTAL"
      P=$(( BASE + N * (88 - BASE) / TOTAL ))
      echo "STAGE:$P:$LABEL 已装 $N/$TOTAL 个包"
      sleep 3
    done
  ) &
  HB=$!
}
pkg_stop() {
  if [ -n "$HB" ]; then
    kill "$HB" 2>/dev/null
    HB=""
  fi
}
verify_and_mark() {
  OUT=$(run_in /opt/venv/bin/python -c 'import hermes_cli, ruamel.yaml, openai, fastapi; print("VERIFY_OK")' 2>&1)
  case "$OUT" in
    *VERIFY_OK*)
      if [ -n "$MARK" ]; then
        echo main > "$MARK" 2>/dev/null
        chmod 0666 "$MARK" 2>/dev/null
      fi
      echo "DEPS_VERIFY_OK"
      return 0
      ;;
  esac
  echo "DEPS_VERIFY_FAIL"
  return 1
}
echo "STAGE:55:步骤4/5 方法1/3：uv sync（按 uv.lock 装依赖）"
pkg_beat 55 88 "方法1 uv sync"
if run_in /bin/sh -c 'cd /opt/hermes && uv sync --frozen --no-dev 2>&1'; then
  pkg_stop
  echo "DEPS_METHOD=uv-sync"
  if verify_and_mark; then
    echo "STAGE:90:依赖安装完成（方法1 uv sync）"
    exit 0
  fi
fi
pkg_stop
echo "STAGE:65:步骤4/5 方法2/3：uv export 导出 requirements"
run_in /bin/sh -c 'cd /opt/hermes && uv export --frozen --no-dev --format requirements-txt -o /tmp/req.txt && grep -v "^-e " /tmp/req.txt > /tmp/req2.txt' 2>&1
REQ=$(grep -c '^[a-zA-Z0-9]' "$RFS/tmp/req2.txt" 2>/dev/null)
case "$REQ" in ''|*[!0-9]*) REQ=88 ;; esac
[ "$REQ" -ge 1 ] || REQ=88
echo "STAGE:70:步骤4/5 方法2/3：新建 venv 并安装依赖（共 $REQ 个包）"
pkg_beat 72 "$REQ" "方法2 uv pip"
if run_in /bin/sh -c 'cd /tmp && uv venv /opt/venv --python /usr/local/bin/python3 --clear && uv pip install --python /opt/venv/bin/python --no-deps -r /tmp/req2.txt 2>&1'; then
  pkg_stop
  fix_editable
  echo "DEPS_METHOD=uv-pip-nodeps"
  if verify_and_mark; then
    echo "STAGE:90:依赖安装完成（方法2 uv+pip）"
    exit 0
  fi
fi
pkg_stop
echo "STAGE:82:步骤4/5 方法3/3：系统 pip install --no-deps"
pkg_beat 82 "$REQ" "方法3 pip"
if run_in /bin/sh -c 'cd /tmp && rm -rf /opt/venv && /usr/local/bin/python3 -m venv /opt/venv && /opt/venv/bin/python -m pip install --no-cache-dir --no-deps -r /tmp/req2.txt 2>&1'; then
  pkg_stop
  fix_editable
  echo "DEPS_METHOD=pip-nodeps"
  if verify_and_mark; then
    echo "STAGE:90:依赖安装完成（方法3 pip）"
    exit 0
  fi
fi
pkg_stop
echo "ALL_DEPS_METHODS_FAILED"
exit 1
