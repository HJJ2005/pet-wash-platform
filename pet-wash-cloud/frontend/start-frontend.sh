#!/bin/bash
# 启动前端测试台（静态页面 + /api 反向代理）
#
#   bash frontend/start-frontend.sh          # 默认 http://127.0.0.1:5500
#   PORT=5600 bash frontend/start-frontend.sh
#
# 前提：后端已启动（bash start-all.sh）

cd "$(dirname "$0")" || exit 1

PY="C:/Users/hjj70/.workbuddy/binaries/python/versions/3.13.12/python.exe"
if [ ! -x "$PY" ]; then
    PY=python
fi

exec "$PY" server.py "$@"
