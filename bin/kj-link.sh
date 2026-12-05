#!/usr/bin/env bash
# 启动 cn.edu.cumt.kjeval.eval.link.LinkFaultService（依赖由 mvn package 复制到 eval/target/lib）
# 由 bin/kj-system.sh 调用的内部启动器；Windows 下由 bin\kj-system.cmd（SystemCli）直接启动各进程，无需单独的 .cmd
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 ${KJ_JVM_OPTS:--Xmx128m -XX:+UseSerialGC} -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.link.LinkFaultService "$@"
