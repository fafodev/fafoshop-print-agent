#!/bin/bash
# Cài fafoshop-print-agent tự khởi động cùng lúc đăng nhập macOS bằng
# LaunchAgent (cơ chế gốc macOS, KHÔNG phải phần mềm thứ 3). Chạy 1 LẦN sau
# khi đã kéo FafoshopPrintAgent.app vào /Applications.
#
# Xem ../README.md và ../../docs/pos-in-hoa-don.md (gốc workspace) để biết
# đầy đủ bối cảnh thiết kế.
set -euo pipefail

APP_PATH="/Applications/FafoshopPrintAgent.app"
LABEL="vn.fafoshop.printagent"
PLIST_DEST="$HOME/Library/LaunchAgents/${LABEL}.plist"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ ! -d "$APP_PATH" ]; then
  echo "Không thấy $APP_PATH — hãy kéo FafoshopPrintAgent.app vào /Applications trước." >&2
  exit 1
fi

mkdir -p "$HOME/Library/LaunchAgents"
sed "s|__APP_PATH__|${APP_PATH}|g" "$SCRIPT_DIR/vn.fafoshop.printagent.plist.template" > "$PLIST_DEST"

# unload trước (nếu đã cài từ lần trước) rồi load lại — idempotent.
launchctl unload "$PLIST_DEST" 2>/dev/null || true
launchctl load "$PLIST_DEST"

echo "Đã cài LaunchAgent tại $PLIST_DEST — agent sẽ tự chạy lúc đăng nhập."
echo "Kiểm tra ngay: curl http://127.0.0.1:9199/health"
