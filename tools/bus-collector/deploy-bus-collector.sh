#!/bin/sh
# 在 Synology NAS 上建置並啟動收集程式（用 SSH 登入 NAS 後以 sudo 執行）。
# 會在這個腳本所在的資料夾執行 docker compose，資料寫到同一個資料夾的 data/。
set -e
export PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH
cd "$(dirname "$0")"
echo "資料夾：$(pwd)"
mkdir -p data
if command -v docker-compose >/dev/null 2>&1; then
    docker-compose up -d --build
else
    docker compose up -d --build
fi
echo "等待程式啟動…"
sleep 15
docker ps --filter name=bus-collector --format '{{.Names}}  {{.Status}}'
docker logs --tail 5 bus-collector
