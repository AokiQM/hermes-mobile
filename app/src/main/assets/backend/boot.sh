#!/system/bin/sh
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
H="$D/hermes_home"
[ -d "$H" ] || mkdir -p "$H"
[ -x "$R/proot" ] || { echo "runtime missing"; exit 2; }
export HERMES_HOME="$H"
export HERMES_DASHBOARD_SESSION_TOKEN=$(cat "$D/token" 2>/dev/null)
if [ -f "$D/hermes.env" ]; then set -a; . "$D/hermes.env"; set +a; fi
"$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -b "$H:/root/.hermes" -w /root \
  /bin/sh -c 'export HERMES_HOME=/root/.hermes; /opt/venv/bin/hermes gateway run >/tmp/gw.log 2>&1 & sleep 2; exec /opt/venv/bin/hermes serve --host 127.0.0.1 --port 9120'
