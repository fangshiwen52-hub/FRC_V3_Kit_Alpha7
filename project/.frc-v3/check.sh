#!/bin/sh
# FRC Commands v3 檢查器入口（macOS / Linux / Git Bash 版）
# 功能：自動尋找本機 JDK 25（優先 WPILib 2027 Alpha 7 內建 JDK）並執行 v3check.jar。
# 用法：
#   ./.frc-v3/check.sh                       檢查目前機器人專案的全部 Java 檔
#   ./.frc-v3/check.sh api CommandGamepad    查詢 Alpha 7 類別的真實公開方法
#   ./.frc-v3/check.sh --help                顯示進階參數（--root、--lib）
D=$(cd "$(dirname "$0")" && pwd)
W=$(cygpath -u "$PUBLIC" 2>/dev/null || true)
for J in \
  ${W:+"$W/wpilib/2027_alpha7/jdk"} \
  "$HOME/wpilib/2027_alpha7/jdk" \
  "$JAVA_HOME" \
  /Library/Java/JavaVirtualMachines/*25*/Contents/Home \
  /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/lib/jvm/java-25-openjdk-* \
  /usr/lib/jvm/*25*; do
  if [ -n "$J" ] && [ -x "$J/bin/javac" ] && "$J/bin/javac" -version 2>&1 | grep -q 'javac 25'; then
    exec "$J/bin/java" -jar "$D/v3check.jar" "$@"
  fi
done
exec java -jar "$D/v3check.jar" "$@"
