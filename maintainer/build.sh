#!/bin/sh
# 重新打包、同步文件並跑全部測試（需要 JDK 25 與 Python 3）。參數會原樣傳給 build.py。
cd "$(dirname "$0")" && exec python3 build.py "${@:---all}"
