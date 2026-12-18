#!/system/bin/sh
D=$(cd "$(dirname "$0")/.." && pwd)
exec > "$D/boot.log" 2>&1
R="$D/runtime_v2"
[ -f "$R/rootfs/bin/busybox" ] || R="$D/runtime"
RFS="$R/rootfs"
H="$D/hermes_home"
[ -f "$RFS/bin/busybox" ] || { echo "runtime missing"; exit 2; }
[ -d "$H" ] || mkdir -p "$H"
mkdir -p "$RFS/root/.hermes"
printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > "$RFS/etc/resolv.conf" 2>/dev/null
mount "$H" "$RFS/root/.hermes" 2>/dev/null
mount -t proc proc "$RFS/proc" 2>/dev/null
mount -t sysfs sys "$RFS/sys" 2>/dev/null
mount /dev "$RFS/dev" 2>/dev/null
export HERMES_DASHBOARD_SESSION_TOKEN=$(cat "$D/token" 2>/dev/null)
if [ -f "$D/hermes.env" ]; then set -a; . "$D/hermes.env"; set +a; fi
mkdir -p "$RFS/root/.hermes" 2>/dev/null
if [ -f "$D/hermes.env" ]; then
  cp "$D/hermes.env" "$H/.env" 2>/dev/null; chmod 644 "$H/.env" 2>/dev/null
  cp "$D/hermes.env" "$RFS/root/.hermes/.env" 2>/dev/null; chmod 644 "$RFS/root/.hermes/.env" 2>/dev/null
fi
if [ -f "$D/hermes-config.yaml" ]; then
  cp "$D/hermes-config.yaml" "$H/config.yaml" 2>/dev/null; chmod 644 "$H/config.yaml" 2>/dev/null
  cp "$D/hermes-config.yaml" "$RFS/root/.hermes/config.yaml" 2>/dev/null; chmod 644 "$RFS/root/.hermes/config.yaml" 2>/dev/null
fi
exec chroot "$RFS" /bin/sh -c 'export PATH=/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/sbin:/bin:/usr/sbin:/usr/bin; export HERMES_HOME=/root/.hermes; export HERMES_ALLOW_ROOT_GATEWAY=1; /opt/venv/bin/hermes gateway run >/tmp/gw.log 2>&1 & sleep 2; exec /opt/venv/bin/hermes serve --host 127.0.0.1 --port 9120'
