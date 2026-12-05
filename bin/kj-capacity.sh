#!/usr/bin/env bash
# 巡检周期容量测评：自动启动分站机架、链路故障服务和中心站，按计划逐组实测（每组约 1～2 分钟）
# 用法：bin/kj-capacity.sh [--mode dev|lab] [--plan standard|quick] [--out 结果.json]
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.capacity.CapacityExperiment "$@"
