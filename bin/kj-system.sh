#!/usr/bin/env bash
# 启动/停止仿真监控系统（测评台架）：3 个分站、链路故障服务、中心站主机 A 与 B。
# 作为测评台架启动，分站测试接口和中心站测试钩子（--test-hooks true）均开启；现场部署不应开启。
# 用法：bin/kj-system.sh start [dev|lab] [缺陷参数，如 none、all、noResume,naiveFraming]
#       bin/kj-system.sh stop
# 硬件接入（可选）：HARDWARE=config/hw-dev.json bin/kj-system.sh start dev
#   先启动配置中的仿真 I/O 站，分站按配置把测点、断电器绑定到设备点位，中心站加载设备台账
cd "$(dirname "$0")/.."
HW_ARGS=()
if [ -n "${HARDWARE:-}" ]; then HW_ARGS=(--hardware "$HARDWARE"); fi
ACTION="${1:-start}"; MODE="${2:-dev}"; DEFECTS="${3:-none}"
CFG="config/mine-$MODE.json"
mkdir -p runtime/logs
stop_all() {
  for f in runtime/*.pid; do
    if [ -f "$f" ]; then kill "$(cat "$f")" 2>/dev/null || true; fi
  done
  sleep 1
}
if [ "$ACTION" = "stop" ]; then stop_all; echo "已停止"; exit 0; fi
USERS_FILE=$("${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.kj.center.DemoAccounts) || exit 1
stop_all
if [ -n "${HARDWARE:-}" ]; then
  nohup bin/kj-iosim.sh "$HARDWARE" > runtime/logs/iosim.out 2>&1 &
  echo $! > runtime/iosim.pid
  sleep 2
fi
for r in 18 19 20; do
  nohup bin/kj-station.sh --config "$CFG" --region $r --defects "$DEFECTS" --test-hooks true "${HW_ARGS[@]}" > runtime/logs/station-$r.out 2>&1 &
  echo $! > runtime/station-$r.pid
done
nohup bin/kj-link.sh --config "$CFG" > runtime/logs/link.out 2>&1 &
echo $! > runtime/link.pid
sleep 2
nohup bin/kj-center.sh --config "$CFG" --role A --defects "$DEFECTS" --test-hooks true --users "$USERS_FILE" --seal-pub runtime/keys/seal-pub.pem --seal-keygen true "${HW_ARGS[@]}" > runtime/logs/center-A.out 2>&1 &
echo $! > runtime/center-A.pid
sleep 2
nohup bin/kj-center.sh --config "$CFG" --role B --defects "$DEFECTS" --test-hooks true --users "$USERS_FILE" --seal-pub runtime/keys/seal-pub.pem --seal-keygen true "${HW_ARGS[@]}" > runtime/logs/center-B.out 2>&1 &
echo $! > runtime/center-B.pid
sleep 3
echo "仿真监控系统已启动（${MODE}，缺陷：${DEFECTS}${HARDWARE:+，硬件配置：$HARDWARE}），日志在 runtime/logs/（*.log 为滚动日志，*.out 为控制台输出）"
