#!/usr/bin/env bash
# 样例数据：在运行中的被测系统上制造几个典型事件，使各页面打开时就有内容；首次运行另外载入 samples/ 中的样例结果并执行闭锁全覆盖测试。
# 用法：bin/kj-samples.sh [--first true] [--user diaodu]
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.samples.SampleCli "$@"
