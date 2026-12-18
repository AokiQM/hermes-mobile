#!/system/bin/sh
pkill -f '/opt/venv/bin/hermes' 2>/dev/null
pkill -f 'hermes_cli' 2>/dev/null
pkill -f 'hermes serve' 2>/dev/null
pkill -f 'hermes gateway' 2>/dev/null
pkill -f 'chroot.*rootfs' 2>/dev/null
sleep 1
pkill -9 -f '/opt/venv/bin/hermes' 2>/dev/null
pkill -9 -f 'hermes_cli' 2>/dev/null
pkill -9 -f 'chroot.*rootfs' 2>/dev/null
echo stopped
