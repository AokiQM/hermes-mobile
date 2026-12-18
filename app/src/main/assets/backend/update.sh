#!/system/bin/sh
V="$1"
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime_v2"
[ -f "$R/rootfs/bin/busybox" ] || R="$D/runtime"
RFS="$R/rootfs"
[ -n "$V" ] || V=main
[ -f "$RFS/bin/busybox" ] || { echo "runtime missing"; exit 2; }
printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > "$RFS/etc/resolv.conf" 2>/dev/null
mount --bind /dev "$RFS/dev" 2>/dev/null
mount -t proc proc "$RFS/proc" 2>/dev/null
mount -t sysfs sys "$RFS/sys" 2>/dev/null
export V
chroot "$RFS" /bin/sh -c '
export PATH=/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/sbin:/bin:/usr/sbin:/usr/bin
cd /opt/hermes || exit 1
git config --global --add safe.directory /opt/hermes 2>/dev/null || true
fetch_try() {
  git fetch --depth 1 origin "$V" && git checkout -f FETCH_HEAD
}
if ! fetch_try; then
  echo "direct github failed, trying mirror"
  git remote set-url origin "https://gh-proxy.com/https://github.com/NousResearch/hermes-agent.git"
  if ! fetch_try; then
    git remote set-url origin "https://ghproxy.net/https://github.com/NousResearch/hermes-agent.git"
    fetch_try || exit 1
  fi
fi
git remote set-url origin "https://github.com/NousResearch/hermes-agent.git" 2>/dev/null || true
uv pip install --python /opt/venv/bin/python -e /opt/hermes 2>&1 | tail -5
'
