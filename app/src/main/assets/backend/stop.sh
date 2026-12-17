#!/system/bin/sh
pkill -f hermes_cli || true
pkill -f "hermes serve" || true
pkill -f "hermes gateway" || true
echo stopped
