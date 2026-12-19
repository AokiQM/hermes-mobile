#!/system/bin/sh
D=$(cd "$(dirname "$0")/.." && pwd)
exec > "$D/boot.log" 2>&1
R=/data/media/0/工作区/Hermes/runtime
RFS="$R/rootfs"
H=/data/media/0/工作区/Hermes/home
[ -f "$RFS/bin/busybox" ] || { echo "runtime missing ($RFS)"; exit 2; }
mkdir -p "$H" "$RFS/root/.hermes" "$RFS/storage" "$RFS/sdcard" 2>/dev/null
mnt() {
  src="$1"
  dst="$2"
  grep -q " $dst " /proc/mounts && return 0
  mount --bind "$src" "$dst" 2>/dev/null
}
mnt /storage "$RFS/storage"
# /sdcard 与 /storage/emulated/0 都直接绑真实 /data/media/0：FUSE 视图 noexec 且子挂载点不跟进来，
# 项目里存的 cwd 是 /storage/emulated/0/...，不绑就会 4001 cwd 不存在
bind_storage() {
  src=/data/media/0
  dst="$1"
  if ! grep -q "^$src $dst " /proc/mounts; then
    umount "$dst" 2>/dev/null
    mount --bind "$src" "$dst" 2>/dev/null
  fi
}
bind_storage "$RFS/sdcard"
mkdir -p "$RFS/storage/emulated/0" 2>/dev/null
bind_storage "$RFS/storage/emulated/0"
for p in system vendor product odm apex data mnt; do
  if [ -d "/$p" ]; then
    mkdir -p "$RFS/$p" 2>/dev/null
    mnt "/$p" "$RFS/$p"
  fi
done
mkdir -p "$RFS/dev" "$RFS/proc" "$RFS/sys" 2>/dev/null
mnt /dev "$RFS/dev"
grep -q " $RFS/proc " /proc/mounts || mount -t proc proc "$RFS/proc" 2>/dev/null
grep -q " $RFS/sys " /proc/mounts || mount -t sysfs sysfs "$RFS/sys" 2>/dev/null
mkdir -p "$RFS/root/.hermes" 2>/dev/null
mnt "$H" "$RFS/root/.hermes"
printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > "$RFS/etc/resolv.conf" 2>/dev/null
export HERMES_DASHBOARD_SESSION_TOKEN=$(cat "$D/token" 2>/dev/null)
if [ -f "$D/hermes.env" ]; then set -a; . "$D/hermes.env"; set +a; fi
if [ -f "$D/hermes.env" ]; then cp "$D/hermes.env" "$H/.env" 2>/dev/null; fi
if [ -f "$D/hermes-config.yaml" ]; then cp "$D/hermes-config.yaml" "$H/config.yaml" 2>/dev/null; fi
chmod 644 "$H/.env" "$H/config.yaml" 2>/dev/null
WORK=$(cat "$D/work_dir" 2>/dev/null)
[ -n "$WORK" ] || WORK="/sdcard/工作区"
exec chroot "$RFS" /bin/sh -c "export PATH=/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin; export HERMES_HOME=/root/.hermes; export HERMES_ALLOW_ROOT_GATEWAY=1; cd '$WORK' 2>/dev/null || cd /; /opt/venv/bin/hermes gateway run >/tmp/gw.log 2>&1 & sleep 2; exec /opt/venv/bin/hermes serve --host 127.0.0.1 --port 9120"
