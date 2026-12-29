#!/bin/sh
# FRC Commands v3 檢查器入口（macOS / Linux / Git Bash）
# 自動尋找 WPILib 內建的 JDK 25 並執行 v3check.jar。
# 用法：
#   sh .frc-v3/check.sh                       檢查目前機器人專案的全部 Java 檔
#   sh .frc-v3/check.sh --only Intake         只列出檔名含 Intake 的檔案
#   sh .frc-v3/check.sh api CommandGamepad    查詢類別真正有的方法與欄位
#   sh .frc-v3/check.sh --help                全部選項
D=$(cd "$(dirname "$0")" && pwd)
# 系統語言不是 UTF-8 時，Java 讀不到中文資料夾名稱
case "$LC_ALL$LC_CTYPE$LANG" in *[Uu][Tt][Ff]*8*) ;; *) export LC_ALL=C.UTF-8 ;; esac
W=$(cygpath -u "$PUBLIC" 2>/dev/null || true)
for J in \
  "$JAVA_HOME" \
  ${W:+"$W"/wpilib/*/jdk} \
  "$HOME"/wpilib/*/jdk \
  /Library/Java/JavaVirtualMachines/*25*/Contents/Home \
  /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/lib/jvm/*25*; do
  if [ -n "$J" ] && [ -x "$J/bin/javac" ] && "$J/bin/javac" -version 2>&1 | grep -q 'javac 25'; then
    exec "$J/bin/java" -jar "$D/v3check.jar" "$@"
  fi
done
if ! command -v java >/dev/null 2>&1; then
  echo "找不到 JDK 25，這次沒有檢查。請先安裝 WPILib 2027，或把 JAVA_HOME 設成 JDK 25 的資料夾。"
  exit 3
fi
exec java -jar "$D/v3check.jar" "$@"
