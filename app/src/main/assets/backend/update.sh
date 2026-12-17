#!/system/bin/sh
V="$1"
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
RFS="$R/rootfs"
[ -n "$V" ] || V=main
[ -x "$RFS/bin/sh" ] || { echo "runtime missing"; exit 2; }
exec chroot "$RFS" /bin/sh -c "cd /opt/hermes && git fetch --depth 1 origin '$V' && git checkout -f FETCH_HEAD && uv pip install --python /opt/venv/bin/python -e /opt/hermes 2>&1 | tail -5"
