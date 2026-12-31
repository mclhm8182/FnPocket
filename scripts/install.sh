#!/usr/bin/env bash
# FnPocket 一键刷入安装器（默认 dry-run，需显式 --yes 才执行写入）
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; NC=$'\033[0m'

info() { printf '%s\n' "$*"; }
ok()   { printf '%s[OK]%s %s\n' "$GREEN" "$NC" "$*"; }
warn() { printf '%s[!]%s %s\n' "$YELLOW" "$NC" "$*"; }
fail() { printf '%s[FAIL]%s %s\n' "$RED" "$NC" "$*"; exit 1; }

DRY_RUN=1
CONFIRMED=0
PACKAGE=""
DEVICE_CODENAME=""
SLOT="a"

usage() {
  cat <<EOF
用法: $0 [选项]

  --dry-run            只预览操作，不写入（默认）
  --yes                允许写入（仍需二次确认）
  --package <zip>      刷机包路径（含 payload/ 与 SHA256SUMS.txt）
  --device <codename>  指定机型代号（默认从已连接设备自动识别）
  --slot <a|b>         A/B 槽位目标，默认 a（A-only 机型忽略此项）
  -h, --help           显示帮助

示例:
  $0 --dry-run --package fnpocket-whyred-1.2.1011.zip
  $0 --yes --package fnpocket-whyred-1.2.1011.zip --device whyred
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY_RUN=1 ;;
    --yes) DRY_RUN=0; CONFIRMED=1 ;;
    --package) PACKAGE="${2:-}"; shift ;;
    --device) DEVICE_CODENAME="${2:-}"; shift ;;
    --slot) SLOT="${2:-}"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) fail "未知参数：$1" ;;
  esac
  shift
done

info "FnPocket 一键安装器"
info "===================="

# 1. 设备检测
"$ROOT_DIR/scripts/check-device.sh" || fail "设备检测未通过，已停止"

if [ -z "$DEVICE_CODENAME" ]; then
  DEVICE_CODENAME="$(adb shell getprop ro.product.device | tr -d '\r')"
fi

CFG="$ROOT_DIR/devices/$DEVICE_CODENAME/device.json"
[ -f "$CFG" ] || fail "未找到机型配置 devices/$DEVICE_CODENAME/device.json"

# 2. 读取机型配置
read -r PARTITION_SCHEME BOOT_PART ROOT_MIN ROOT_REC ROOT_NOTE < <(
  python3 - "$CFG" <<'PY'
import json, sys
with open(sys.argv[1], encoding='utf-8') as f:
    d = json.load(f)
p = d['partitions']['fnos_root']
print(d.get('partition_scheme','A-only'),
      d.get('boot_partition','boot'),
      p.get('min_size_gib',12),
      p.get('recommended_size_gib',20),
      p.get('note','').replace('\n',' '))
PY
)
ok "机型配置：$DEVICE_CODENAME（$PARTITION_SCHEME，boot=$BOOT_PART）"
info "fnos_root 要求：ext4，最小 ${ROOT_MIN} GiB，建议 >= ${ROOT_REC} GiB"
info "分区备注：$ROOT_NOTE"

# 3. 刷机包检查
[ -n "$PACKAGE" ] || fail "请用 --package 指定刷机包路径"
[ -f "$PACKAGE" ] || fail "刷机包不存在：$PACKAGE"
ok "刷机包：$PACKAGE"

# 4. 校验 SHA256（若包目录旁有 SHA256SUMS.txt）
SUMS="$(dirname "$PACKAGE")/SHA256SUMS.txt"
if [ -f "$SUMS" ]; then
  info "校验刷机包 SHA256 ..."
  (cd "$(dirname "$PACKAGE")" && sha256sum -c "$(basename "$SUMS")" 2>/dev/null | grep -F "$(basename "$PACKAGE")") \
    && ok "SHA256 校验通过" || warn "未能自动校验该分卷，请手工核对 SHA256SUMS.txt"
else
  warn "未找到 SHA256SUMS.txt，请务必自行核对官方校验值"
fi

# 5. 解包与 payload 检查
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/fnpocket.XXXXXX")"
if command -v unzip >/dev/null 2>&1; then
  unzip -q "$PACKAGE" -d "$WORK_DIR" || fail "解压失败"
else
  fail "未找到 unzip，无法解包"
fi
BOOT_IMG="payload/boot-${DEVICE_CODENAME}.img"
if [ ! -f "$WORK_DIR/$BOOT_IMG" ]; then
  BOOT_IMG="payload/boot-fnos-generic.img"
fi
for needed in "payload/fnos-rootfs.tar.gz" "$BOOT_IMG"; do
  [ -f "$WORK_DIR/$needed" ] || fail "刷机包缺少 $needed；请确认使用与 $DEVICE_CODENAME 匹配的完整刷机包"
done
ok "payload 完整（rootfs + $BOOT_IMG）"

# 6. 前置条件提示
info ""
warn "刷机前请确认："
info "  1. 已解锁 Bootloader，可进入 TWRP 且 adb devices 能识别"
info "  2. 已手动创建 fnos_root（ext4，建议 >= ${ROOT_REC} GiB）与 fnos_vol 分区"
info "  3. 已完整备份原机重要数据与 boot 镜像"
if [ "$PARTITION_SCHEME" = "A/B" ]; then
  if [ "$SLOT" = "a" ]; then BOOT_DEV="/dev/block/by-name/boot_a"; else BOOT_DEV="/dev/block/by-name/boot_b"; fi
  info "  4. 目标槽位：$SLOT（$BOOT_DEV）"
else
  BOOT_DEV="/dev/block/by-name/$BOOT_PART"
  info "  4. A-only 分区，boot 设备：$BOOT_DEV"
fi
info ""

if [ "$DRY_RUN" -eq 1 ]; then
  ok "dry-run 完成：未执行任何写入。确认无误后加 --yes 重新运行"
  rm -rf "$WORK_DIR"
  exit 0
fi

# 7. 危险写入二次确认
info "${RED}警告：此操作将清空 fnos_root 并覆盖 $BOOT_DEV，可能导致变砖或数据丢失！${NC}"
printf '输入大写 YES 确认继续：'
read -r answer
[ "$answer" = "YES" ] || fail "未确认，已停止"

BACKUP_DIR="$(dirname "$PACKAGE")/backup"
mkdir -p "$BACKUP_DIR"

# 8. 备份当前 boot
info "备份原 boot 到 $BACKUP_DIR/boot_${DEVICE_CODENAME}.before.img ..."
if adb shell "[ -b $BOOT_DEV ]" 2>/dev/null; then
  adb shell "dd if=$BOOT_DEV of=/sdcard/fnpocket-boot-backup.img bs=1M" >/dev/null 2>&1 || warn "备份失败，请手动在 TWRP 中备份 boot"
  adb pull /sdcard/fnpocket-boot-backup.img "$BACKUP_DIR/boot_${DEVICE_CODENAME}.before.img" >/dev/null 2>&1 || true
else
  fail "未找到 $BOOT_DEV，请确认已进入 TWRP 且分区设备节点存在"
fi

# 9. 写入 rootfs 与 boot
info "写入 fnos_root（只清空并解压 rootfs，不分区、不格式化）..."
if ! adb shell '[ -b /dev/block/by-name/fnos_root ]' 2>/dev/null; then
  fail "未找到 fnos_root 分区，请先在 TWRP 中按机型要求创建 ext4 分区"
fi
adb push "$WORK_DIR/payload/fnos-rootfs.tar.gz" /sdcard/fnpocket-rootfs.tar.gz >/dev/null
adb shell "mkdir -p /fnpocket_mnt && mount -t ext4 /dev/block/by-name/fnos_root /fnpocket_mnt && rm -rf /fnpocket_mnt/* && tar -xzf /sdcard/fnpocket-rootfs.tar.gz -C /fnpocket_mnt && sync && umount /fnpocket_mnt" \
  || fail "rootfs 写入失败，请检查 TWRP 环境并恢复 boot 备份"

info "写入 $BOOT_DEV ..."
adb push "$WORK_DIR/$BOOT_IMG" /sdcard/fnpocket-boot.img >/dev/null
adb shell "dd if=/sdcard/fnpocket-boot.img of=$BOOT_DEV bs=1M status=none" || fail "boot 写入失败"

rm -rf "$WORK_DIR"
ok "写入完成。重启后浏览器访问 http://<手机IP>:5666，默认账号 admin；密码以所刷 rootfs 版本为准，首次登录请立即修改"
