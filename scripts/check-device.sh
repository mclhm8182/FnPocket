#!/usr/bin/env bash
# FnPocket 设备检测：只读，不改动手机任何数据
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; NC=$'\033[0m'

info() { printf '%s\n' "$*"; }
ok()   { printf '%s[OK]%s %s\n' "$GREEN" "$NC" "$*"; }
warn() { printf '%s[!]%s %s\n' "$YELLOW" "$NC" "$*"; }
fail() { printf '%s[FAIL]%s %s\n' "$RED" "$NC" "$*"; }

info "FnPocket 设备检测（只读）"
info "========================"

if ! command -v adb >/dev/null 2>&1; then
  fail "未找到 adb，请先安装 Android Platform Tools"
  exit 1
fi
ok "adb 可用：$(adb version | head -n 1)"

DEVICES="$(adb devices | awk 'NR>1 && $2=="device" {print $1}')"
if [ -z "$DEVICES" ]; then
  fail "没有已授权的 adb 设备，请连接手机并允许 USB 调试"
  exit 1
fi
ok "已连接设备：$(echo "$DEVICES" | tr '\n' ' ')"

DEVICE_CODENAME="$(adb shell getprop ro.product.device | tr -d '\r')"
BOOT_DEVICE="$(adb shell getprop ro.boot.device | tr -d '\r')"
MODEL="$(adb shell getprop ro.product.model | tr -d '\r')"
VBSTATE="$(adb shell getprop ro.boot.verifiedbootstate | tr -d '\r')"
BATTERY="$(adb shell dumpsys battery | awk '/level:/ {gsub(/[^0-9]/,"",$2); print $2; exit}')"

info ""
info "机型代号 (ro.product.device) : $DEVICE_CODENAME"
info "启动设备 (ro.boot.device)    : $BOOT_DEVICE"
info "型号 (ro.product.model)      : $MODEL"
info "验证启动状态                 : ${VBSTATE:-未知}"
info "电量                         : ${BATTERY:-未知}%"

info ""
SUPPORTED=0
for cfg in "$ROOT_DIR"/devices/*/device.json; do
  [ -f "$cfg" ] || continue
  codename="$(grep -o '"codename"[[:space:]]*:[[:space:]]*"[^"]*"' "$cfg" | head -n 1 | cut -d'"' -f4)"
  [ -n "$codename" ] || continue
  if [ "$codename" = "$DEVICE_CODENAME" ] || [ "$codename" = "$BOOT_DEVICE" ]; then
    ok "匹配到已登记机型配置：$(basename "$(dirname "$cfg")")"
    SUPPORTED=1
  fi
done
if [ "$SUPPORTED" -eq 0 ]; then
  warn "当前机型尚未在 devices/ 中登记，不要继续刷入"
fi

if [ "$VBSTATE" = "green" ]; then
  warn "Bootloader 可能未解锁（verifiedbootstate=green），需先解锁"
elif [ "$VBSTATE" = "orange" ]; then
  ok "Bootloader 已解锁（verifiedbootstate=orange）"
else
  warn "无法从 verifiedbootstate 判断解锁状态，请在 fastboot 下确认"
fi

if [ -n "${BATTERY:-}" ] && [ "$BATTERY" -lt 50 ]; then
  warn "电量低于 50%，建议充电后再刷机"
elif [ -n "${BATTERY:-}" ]; then
  ok "电量充足"
fi

info ""
if [ "$SUPPORTED" -eq 1 ]; then
  ok "检测完成：可进入安装流程（请先阅读 README 的风险提示）"
else
  fail "检测完成：当前机型不受支持，停止操作"
  exit 1
fi
