#!/usr/bin/env bash
# 验收案例：菜单列出 9 个案例，每个案例自动启动被测系统、执行相关测评项、与预期比对，并在浏览器中打开 HTML 验收记录。
# 用法：bin/kj-cases.sh [案例编号|all] [--mode lab] [--browser false]；记录保存在 runtime/cases/
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.eval.cases.CaseCli "$@"
