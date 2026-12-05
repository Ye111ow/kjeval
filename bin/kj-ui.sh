#!/usr/bin/env bash
# 启动测评平台桌面端。无桌面环境截图时设置 HEADLESS=1（Monocle 无头渲染）。
cd "$(dirname "$0")/.."
EXTRA=()
if [ "${HEADLESS:-0}" = "1" ]; then
  EXTRA=(-Dglass.platform=Monocle -Dmonocle.platform=Headless -Dprism.order=sw -Dheadless.geometry=1920x1080-32)
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 "${EXTRA[@]}" -cp "ui/target/lib/*:ui/target/classes" cn.edu.cumt.kjeval.ui.Main "$@"
