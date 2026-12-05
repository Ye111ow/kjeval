#!/usr/bin/env bash
# 知识库回测：用完整的 Methane 公开数据集回放全部规则，统计触发频次与 ISA-18.2 报警管理指标
# 用法：bin/kj-kb.sh [--data methane_data.zip] [--out runtime/kb/backtest.json] [--limit 行数]
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.kb.KbBacktest "$@"
