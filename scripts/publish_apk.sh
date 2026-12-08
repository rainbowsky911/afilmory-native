#!/bin/sh
# 一键发布 APK 到 R2（凭证/代理绕过/回验判据见 r2-upload skill，本脚本不持凭证）：
#   1) 日期戳归档 key  apk/afilmory-v<versionName>-<YYYYMMDD>.apk
#      —— 不可变归档：新 key 从未被 GET 过、天然免疫边缘缓存；直链/回滚/文件名自证身份用这个
#   2) 固定别名      apk/afilmory.apk 覆盖发布（README 的人肉链接，全仓库唯一消费方）
#      —— zone edge_cache_ttl=7200 是强制覆盖（对象级 Cache-Control 无效），覆盖后必须 purge
# 用法：scripts/publish_apk.sh [apk 路径]   默认 app/build/outputs/apk/debug/app-debug.apk
# 前置：gradle assembleDebug 已跑；版本号由 git 自动生成（见 app/build.gradle）
set -e
cd "$(dirname "$0")/.."
APK=${1:-app/build/outputs/apk/debug/app-debug.apk}
[ -f "$APK" ] || { echo "缺 $APK —— 先跑 gradle assembleDebug"; exit 1; }
AAPT=~/Library/Android/sdk/build-tools/34.0.0/aapt2
VER=$("$AAPT" dump badging "$APK" | head -1 | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
[ -n "$VER" ] || { echo "读不到 versionName，包不对？"; exit 1; }
STAMP=$(date +%Y%m%d)
PUB=~/.config/opencode/skills/r2-upload/scripts/r2_publish.py
KEY_DATE="apk/afilmory-v${VER}-${STAMP}.apk"

python3 "$PUB" --file "$APK" --key "$KEY_DATE"
python3 "$PUB" --file "$APK" --key apk/afilmory.apk

# purge 两个 key（zone dawei666.asia）。日期戳 key 首发布本免疫，但同一天重发会同名覆盖，统一 purge
TOKEN=$(cat ~/.config/opencode/secrets/cf_api_token)
curl -s --noproxy '*' --max-time 30 -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  --data "{\"files\":[\"https://img.dawei666.asia/${KEY_DATE}\",\"https://img.dawei666.asia/apk/afilmory.apk\"]}" \
  'https://api.cloudflare.com/client/v4/zones/6a0e995ab3fe6dfa7c73ef6dd34e887c/purge_cache' \
  | python3 -c 'import json,sys; assert json.load(sys.stdin)["success"], "purge 失败"'
echo "purge success"
sleep 6

# 普通 URL（不带穿透参数）回验 sha256：用户拿到的字节才算数
L=$(shasum -a 256 "$APK" | cut -d' ' -f1)
T=$(mktemp)
for K in "$KEY_DATE" apk/afilmory.apk; do
  curl -s --noproxy '*' --max-time 120 "https://img.dawei666.asia/$K" -o "$T"
  R=$(shasum -a 256 "$T" | cut -d' ' -f1)
  [ "$L" = "$R" ] || { echo "✗ $K 公网字节与本地不符"; rm -f "$T"; exit 1; }
  echo "✓ $K sha256 一致"
done
rm -f "$T"
echo "日期戳直链: https://img.dawei666.asia/${KEY_DATE}"
echo "固定别名:   https://img.dawei666.asia/apk/afilmory.apk"
