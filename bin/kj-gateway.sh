#!/usr/bin/env bash
# 启动 cn.edu.cumt.kjeval.datasource.ModbusGatewaySimulator（依赖由 mvn package 复制到 eval/target/lib）
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.datasource.ModbusGatewaySimulator "$@"
