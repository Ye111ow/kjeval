#!/usr/bin/env bash
# 启动硬件配置中的仿真 I/O 站（真实 Modbus TCP 从站，代替尚未接入的 I/O 模块）
# 用法：bin/kj-iosim.sh [config/hw-dev.json]
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 ${KJ_JVM_OPTS:--Xmx64m -XX:+UseSerialGC} -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.datasource.hw.IoStationCli "$@"
