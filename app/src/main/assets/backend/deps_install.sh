#!/system/bin/sh
RFS="$1"
INDEX="$2"
[ -d "$RFS" ] || { echo "rootfs missing: $RFS"; exit 2; }
printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > "$RFS/etc/resolv.conf" 2>/dev/null
mount /dev "$RFS/dev" 2>/dev/null
mount -t proc proc "$RFS/proc" 2>/dev/null
mount -t sysfs sys "$RFS/sys" 2>/dev/null
[ -e "$RFS/dev/null" ] || echo "WARN_MOUNT_DEV_FAILED"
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
echo "== attempt 1: uv sync =="
if run_in /bin/sh -c 'cd /opt/hermes && uv sync --frozen --no-dev 2>&1'; then
  echo "DEPS_METHOD=uv-sync"
  exit 0
fi
echo "== attempt 2: uv export + uv pip install --no-deps =="
run_in /bin/sh -c 'cd /opt/hermes && uv export --frozen --no-dev --format requirements-txt -o /tmp/req.txt && grep -v "^-e " /tmp/req.txt > /tmp/req2.txt' 2>&1
echo "-- install into fresh venv --"
if run_in /bin/sh -c 'cd /tmp && uv venv /opt/venv --python /usr/local/bin/python3 --clear && uv pip install --python /opt/venv/bin/python --no-deps -r /tmp/req2.txt 2>&1'; then
  fix_editable
  echo "DEPS_METHOD=uv-pip-nodeps"
  exit 0
fi
echo "== attempt 3: system venv + pip --no-deps =="
if run_in /bin/sh -c 'cd /tmp && rm -rf /opt/venv && /usr/local/bin/python3 -m venv /opt/venv && /opt/venv/bin/python -m pip install --no-cache-dir --no-deps -r /tmp/req2.txt 2>&1'; then
  fix_editable
  echo "DEPS_METHOD=pip-nodeps"
  exit 0
fi
echo "ALL_DEPS_METHODS_FAILED"
exit 1
