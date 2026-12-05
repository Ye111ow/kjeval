#!/usr/bin/env bash
# 课堂演示：启动完整系统（仿真 I/O 站、用户管理、历史库），生成样例数据，再以调度主任身份打开桌面端
# 用法：bin/kj-demo.sh [用户名] [口令]   （演示账号见 README“演示账号”，仅用于实验环境）
cd "$(dirname "$0")/.."
USER_NAME="${1:-diaodu}"
if [ "$#" -gt 1 ]; then export KJ_PASSWORD="$2"; fi
HARDWARE=config/hw-dev.json bin/kj-system.sh start dev none || exit 1
echo "等待 20 秒积累数据……"
sleep 20
echo "生成样例数据（约 30 秒，首次约 1 分钟）……"
bin/kj-samples.sh --config config/mine-dev.json --user "$USER_NAME"
exec bin/kj-ui.sh --config config/mine-dev.json --hardware config/hw-dev.json --user "$USER_NAME"
