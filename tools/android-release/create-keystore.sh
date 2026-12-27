#!/bin/bash
# 建立 Android 正式簽章金鑰：android/release.jks 與 android/keystore.properties（都不進版本控制）。
# 密碼由你在終端機輸入，不會顯示在畫面上，也不會出現在指令列參數裡。
set -euo pipefail
dir="${1:-$(cd "$(dirname "$0")/../../android" && pwd)}"
store="$dir/release.jks"
props="$dir/keystore.properties"

if [[ -e "$store" || -e "$props" ]]; then
  echo "已經有金鑰了（$store 或 $props），不覆蓋。換掉金鑰會讓已安裝的使用者無法更新。" >&2
  exit 1
fi
command -v keytool >/dev/null || { echo "找不到 keytool，請先安裝 JDK 17。" >&2; exit 1; }

IFS= read -r -s -p "設定金鑰密碼（至少 8 個字）：" PASS; echo
IFS= read -r -s -p "再輸入一次：" AGAIN; echo
[[ "$PASS" == "$AGAIN" ]] || { echo "兩次輸入不一樣。" >&2; exit 1; }
[[ ${#PASS} -ge 8 ]] || { echo "密碼至少要 8 個字。" >&2; exit 1; }
# keystore.properties 用 Latin-1 讀取，開頭的空白會被去掉
if LC_ALL=C grep -q '[^ -~]' <<<"$PASS" || [[ "$PASS" == " "* ]]; then
  echo "密碼只能用英文、數字、符號，且不能以空白開頭。" >&2
  exit 1
fi

umask 077
export PASS
keytool -genkeypair -keystore "$store" -storetype PKCS12 -alias transit -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=TaiwanTransit" -storepass:env PASS -keypass:env PASS
escaped="${PASS//\\/\\\\}"
printf 'storeFile=release.jks\nstorePassword=%s\nkeyAlias=transit\nkeyPassword=%s\n' "$escaped" "$escaped" > "$props"

echo
echo "完成：$store、$props"
echo "請把這兩個檔案和密碼備份到這臺電腦以外的地方。弄丟了，已安裝的人只能移除 App 重裝。"
