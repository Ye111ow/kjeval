#!/usr/bin/env bash
# 关键记录加密存档管理：生成密钥对、校验哈希链、用私钥核查历史库（见 SealCli）
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.kj.center.SealCli "$@"
