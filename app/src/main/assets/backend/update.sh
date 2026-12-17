#!/system/bin/sh
V="$1"
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
[ -n "$V" ] || V=main
"$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -w /root \
  /bin/sh -c "cd /opt/hermes && git fetch --depth 1 origin $V && git checkout FETCH_HEAD && /opt/venv/bin/pip install -e ."
