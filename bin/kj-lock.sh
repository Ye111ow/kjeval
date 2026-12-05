#!/usr/bin/env bash
# 闭锁全覆盖测试（命令行），结果写入闭锁测试台账
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.lock.LockCli "$@"
