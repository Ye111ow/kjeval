#!/usr/bin/env bash
# 知识库检索评测：在标注查询集（kb/qrels.yaml）上对六种检索模式计算 Hit@1/3/5、MRR 与拒答情况
# 用法：bin/kj-kbeval.sh [输出文件，默认 runtime/kb/retrieval.json] [标注集，默认 kb/qrels.yaml；留出集 kb/qrels-holdout.yaml]
cd "$(dirname "$0")/.."
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp "eval/target/lib/*:eval/target/classes" cn.edu.cumt.kjeval.kj.kb.RetrievalEval "$@"
