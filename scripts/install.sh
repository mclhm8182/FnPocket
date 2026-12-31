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
SLOT="a"

usage() {
  cat <<EOF
用法: $0 [选项]

  --dry-run            只预览操作，不写入（默认）
  --yes                允许写入（仍需二次确认）
  --package <zip>      刷机包路径（含 payload/ 与 SHA256SUMS.txt）
  --slot <a|b>         目标槽位，默认 a
  -h, --help           显示帮助

示例:
  $0 --dry-run --package K40-fnOS-V3.1.0-flashpkg.zip
  $0 --yes --package K40-fnOS-V3.1.0-flashpkg.zip --slot a
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY_RUN=1 ;;
    --yes) DRY_RUN=0; CONFIRMED=1 ;;
    --package) PACKAGE="${2:-}"; shift ;;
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

# 2. 刷机包检查
[ -n "$PACKAGE" ] || fail "请用 --package 指定刷机包路径"
[ -f "$PACKAGE" ] || fail "刷机包不存在：$PACKAGE"
ok "刷机包：$PACKAGE"

# 3. 校验 SHA256（若包目录旁有 SHA256SUMS.txt）
SUMS="$(dirname "$PACKAGE")/SHA256SUMS.txt"
if [ -f "$SUMS" ]; then
  info "校验刷机包 SHA256 ..."
  (cd "$(dirname "$PACKAGE")" && sha256sum -c "$(basename "$SUMS")" 2>/dev/null | grep -F "$(basename "$PACKAGE")") \
    && ok "SHA256 校验通过" || warn "未能自动校验该分卷，请手工核对 SHA256SUMS.txt"
else
  warn "未找到 SHA256SUMS.txt，请务必自行核对官方校验值"
fi

# 4. 解包与 payload 检查
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/fnpocket.XXXXXX")"
if command -v unzip >/dev/null 2>&1; then
  unzip -q "$PACKAGE" -d "$WORK_DIR" || fail "解压失败"
fi
for needed in payload/fnos-rootfs.tar.gz payload/boot-fnos-generic.img; do
  [ -f "$WORK_DIR/$needed" ] || fail "刷机包缺少 $needed；请确认使用 FnPocket/上游的完整刷机包"
done
ok "payload 完整（rootfs + boot）"

# 5. 前置条件提示
info ""
warn "刷机前请确认："
info "  1. 已解锁 Bootloader，可进入 TWRP 且 adb devices 能识别"
info "  2. 已手动创建 fnos_root（ext4，建议 >= 24 GiB）与 fnos_vol 分区"
info "  3. 已完整备份原机重要数据与 boot 镜像"
info "  4. 目标槽位：$SLOT"
info ""

if [ "$DRY_RUN" -eq 1 ]; then
  ok "dry-run 完成：未执行任何写入。确认无误后加 --yes 重新运行"
  rm -rf "$WORK_DIR"
  exit 0
fi

# 6. 危险写入二次确认
info "${RED}警告：此操作将清空 fnos_root 并覆盖目标槽位 boot，可能导致变砖或数据丢失！${NC}"
printf '输入大写 YES 确认继续：'
read -r answer
[ "$answer" = "YES" ] || fail "未确认，已停止"

BACKUP_DIR="$(dirname "$PACKAGE")/backup"
mkdir -p "$BACKUP_DIR"

# 7. 备份当前 boot（通过 TWRP 下的 dd，若路径存在）
info "备份目标槽位原 boot 到 $BACKUP_DIR/boot_${SLOT}.before.img ..."
if adb shell '[ -b /dev/block/by-name/boot_a ]' 2>/dev/null; then
  if [ "$SLOT" = "a" ]; then BOOT_DEV="/dev/block/by-name/boot_a"; else BOOT_DEV="/dev/block/by-name/boot_b"; fi
  adb shell "dd if=$BOOT_DEV of=/sdcard/fnpocket-boot-backup.img bs=1M" >/dev/null 2>&1 || warn "备份失败，请手动在 TWRP 中备份 boot"
  adb pull /sdcard/fnpocket-boot-backup.img "$BACKUP_DIR/boot_${SLOT}.before.img" >/dev/null 2>&1 || true
else
  warn "当前环境未检测到 boot 块设备，请确认已进入 TWRP"
fi

# 8. 写入 rootfs 与 boot
info "写入 fnos_root（只清空并解压 rootfs，不分区、不格式化）..."
if ! adb shell '[ -b /dev/block/by-name/fnos_root ]' 2>/dev/null; then
  fail "未找到 fnos_root 分区，请先在 TWRP 中按机型要求手动创建 ext4 分区"
fi
adb push "$WORK_DIR/payload/fnos-rootfs.tar.gz" /sdcard/fnpocket-rootfs.tar.gz >/dev/null
adb shell "mkdir -p /fnpocket_mnt && mount -t ext4 /dev/block/by-name/fnos_root /fnpocket_mnt && rm -rf /fnpocket_mnt/* && tar -xzf /sdcard/fnpocket-rootfs.tar.gz -C /fnpocket_mnt && sync && umount /fnpocket_mnt" \
  || fail "rootfs 写入失败，请检查 TWRP 环境并恢复 boot 备份"

info "写入 boot_${SLOT} ..."
if [ -n "${BOOT_DEV:-}" ]; then
  adb push "$WORK_DIR/payload/boot-fnos-generic.img" /sdcard/fnpocket-boot.img >/dev/null
  adb shell "dd if=/sdcard/fnpocket-boot.img of=$BOOT_DEV bs=1M status=none" || fail "boot 写入失败"
else
  fail "未找到目标 boot 分区，已停止（fnos_root 可能已写入，请恢复备份）"
fi

rm -rf "$WORK_DIR"
ok "写入完成。重启后浏览器访问 http://<手机IP>:5666，默认 admin / admin1234567891011，首次登录请立即改密码"
