#!/usr/bin/env bash
# FnPocket 设备检测：只读，不改动手机任何数据
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; NC=$'\033[0m'

info() { printf '%s\n' "$*"; }
ok()   { printf '%s[OK]%s %s\n' "$GREEN" "$NC" "$*"; }
warn() { printf '%s[!]%s %s\n' "$YELLOW" "$NC" "$*"; }
fail() { printf '%s[FAIL]%s %s\n' "$RED" "$NC" "$*"; }

LIST_ONLY=0
for arg in "$@"; do
  case "$arg" in
    --list) LIST_ONLY=1 ;;
    -h|--help) info "用法: $0 [--list]  (--list 仅列出已登记机型，无需连接手机)"; exit 0 ;;
    *) fail "未知参数：$arg" ;;
  esac
done

info "FnPocket 设备检测（只读）"
info "========================"

info ""
info "已登记适配目标："
if command -v python3 >/dev/null 2>&1; then
  python3 - "$ROOT_DIR/devices" <<'PY'
import glob, json, os, sys
for cfg in sorted(glob.glob(os.path.join(sys.argv[1], '*', 'device.json'))):
    with open(cfg, encoding='utf-8') as f:
        d = json.load(f)
    print(f"  - {d['codename']:8s} | Tier {d.get('tier','?')} | {d.get('status','?'):18s} | {d.get('architecture','?'):8s} | {d.get('partition_scheme','?'):6s} | {d['name']}")
PY
else
  for cfg in "$ROOT_DIR"/devices/*/device.json; do
    [ -f "$cfg" ] || continue
    codename="$(grep -o '"codename"[[:space:]]*:[[:space:]]*"[^"]*"' "$cfg" | head -n 1 | cut -d'"' -f4)"
    info "  - ${codename}"
  done
fi

if [ "$LIST_ONLY" -eq 1 ]; then
  exit 0
fi

info ""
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
ABI="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
VBSTATE="$(adb shell getprop ro.boot.verifiedbootstate | tr -d '\r')"
BATTERY="$(adb shell dumpsys battery | awk '/level:/ {gsub(/[^0-9]/,"",$2); print $2; exit}')"
TOTAL_RAM_KB="$(adb shell "awk '/MemTotal:/ {print \$2}' /proc/meminfo" | tr -d '\r')"
DATA_SIZE_KB="$(adb shell df -k /data | awk 'NR==2 {print $2}')"

info ""
info "机型代号 (ro.product.device) : $DEVICE_CODENAME"
info "启动设备 (ro.boot.device)    : $BOOT_DEVICE"
info "型号 (ro.product.model)      : $MODEL"
info "CPU ABI                      : ${ABI:-未知}"
info "验证启动状态                 : ${VBSTATE:-未知}"
info "电量                         : ${BATTERY:-未知}%"
if [ -n "${TOTAL_RAM_KB:-}" ]; then
  info "运行内存                     : $((TOTAL_RAM_KB / 1024 / 1024)) GiB"
fi
if [ -n "${DATA_SIZE_KB:-}" ]; then
  info "/data 总容量                 : $((DATA_SIZE_KB / 1024 / 1024)) GiB"
fi

# 架构硬门槛：fnOS ARM 版只支持 aarch64
info ""
if [ "${ABI:-}" = "arm64-v8a" ]; then
  ok "架构为 arm64-v8a，满足 fnOS ARM 版要求"
else
  fail "当前 ABI 为 ${ABI:-未知}，fnOS ARM 版只支持 64 位 ARM（arm64-v8a），无法原生安装"
  exit 1
fi

info ""
SUPPORTED=0
MATCHED_CFG=""
for cfg in "$ROOT_DIR"/devices/*/device.json; do
  [ -f "$cfg" ] || continue
  codename="$(grep -o '"codename"[[:space:]]*:[[:space:]]*"[^"]*"' "$cfg" | head -n 1 | cut -d'"' -f4)"
  [ -n "$codename" ] || continue
  if [ "$codename" = "$DEVICE_CODENAME" ] || [ "$codename" = "$BOOT_DEVICE" ]; then
    ok "匹配到已登记机型配置：$(basename "$(dirname "$cfg")")"
    SUPPORTED=1
    MATCHED_CFG="$cfg"
  fi
done
if [ "$SUPPORTED" -eq 0 ]; then
  warn "当前机型尚未在 devices/ 中登记，不要继续刷入"
  info "若满足 arm64-v8a、Bootloader 可解锁、内存 >= 2GB、闪存 >= 32GB，可按 docs/DEVICE_PORTING.md 提交新机型配置"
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

if [ -n "${MATCHED_CFG:-}" ] && command -v python3 >/dev/null 2>&1; then
  python3 - "$MATCHED_CFG" <<'PY'
import json, sys
with open(sys.argv[1], encoding='utf-8') as f:
    d = json.load(f)
print(f"\n  分区方案 : {d.get('partition_scheme','未知')}   boot 分区 : {d.get('boot_partition','未知')}")
print(f"  fnos_root: ext4, 建议 >= {d['partitions']['fnos_root'].get('recommended_size_gib','?')} GiB")
print(f"  备注     : {d['partitions']['fnos_root'].get('note','')}")
PY
fi

info ""
if [ "$SUPPORTED" -eq 1 ]; then
  ok "检测完成：可进入安装流程（请先阅读 README 的风险提示）"
else
  fail "检测完成：当前机型不受支持，停止操作"
  exit 1
fi
