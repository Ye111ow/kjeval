#!/usr/bin/env bash
# lab 模式地址配置：在回环网卡上添加/删除 172.22.17~36 网段内测评所需的地址（需要管理员权限）。
# 支持 macOS（lo0 别名）与 Linux（lo 附加地址）；Windows 见 bin/lab-alias.ps1。
# 用法：sudo bin/lab-alias.sh up    添加
#       sudo bin/lab-alias.sh down  删除
#       bin/lab-alias.sh check      只检查（不需要管理员权限）
# 地址只在本次开机期间有效，重启后自动消失。
#   172.22.17.10 / .11 中心站主机 A / B   172.22.17.20 测评控制台   172.22.17.31 链路故障服务（测评节点）
#   172.22.17.33 Modbus TCP 网关（模拟或真实）
#   每个井下区域 172.22.N（N=18~36）：.2 链路故障代理  .10 井下分站（.20/.100 预留）
set -e
ACTION="${1:-up}"
ADDRS=(172.22.17.10 172.22.17.11 172.22.17.20 172.22.17.31 172.22.17.33)
for n in $(seq 18 36); do
  ADDRS+=("172.22.$n.2" "172.22.$n.10" "172.22.$n.20" "172.22.$n.100")
done
OS="$(uname -s)"
count() {
  if [ "$OS" = "Darwin" ]; then ifconfig lo0 | grep -c "inet 172.22." || true
  else ip -4 addr show dev lo | grep -c "inet 172.22." || true; fi
}
if [ "$ACTION" = "check" ]; then
  c=$(count); echo "当前回环网卡上的 172.22 地址数：$c / ${#ADDRS[@]}"
  [ "$c" -ge "${#ADDRS[@]}" ] && echo "lab 地址已就绪" || echo "lab 地址未就绪，请用管理员权限执行：sudo $0 up"
  exit 0
fi
for a in "${ADDRS[@]}"; do
  if [ "$OS" = "Darwin" ]; then
    if [ "$ACTION" = "up" ]; then ifconfig lo0 alias "$a" netmask 255.255.255.255 up
    else ifconfig lo0 -alias "$a" 2>/dev/null || true; fi
  else
    if [ "$ACTION" = "up" ]; then ip addr add "$a/32" dev lo 2>/dev/null || true
    else ip addr del "$a/32" dev lo 2>/dev/null || true; fi
  fi
done
if [ "$ACTION" = "up" ]; then echo "已添加 ${#ADDRS[@]} 个地址"; else echo "已删除 ${#ADDRS[@]} 个地址"; fi
echo "当前回环网卡上的 172.22 地址数：$(count)"
