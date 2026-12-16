#!/bin/zsh
# 免費開發者帳號簽的 App 7 天就打不開。這支腳本由 launchd 每小時叫一次：
# 每臺 iPhone 每天重新簽名、覆蓋安裝一次「搭車通」，期限就會一直往後延。
#
#   auto-reinstall.sh           照常規則（今天裝過的手機會跳過）
#   auto-reinstall.sh --force   忽略「今天已裝過」，立刻重裝
#
# 只會覆蓋安裝，絕不移除 App；Team、Bundle ID、App Group 也不能改，
# 否則手機上的收藏與 TDX 金鑰會不見。

set -u
zmodload zsh/system

PROJECT_DIR="${0:A:h:h:h}"
PROJECT="$PROJECT_DIR/TaiwanTransit.xcodeproj"
SCHEME="TaiwanTransit"
CONFIG="Debug"
BUNDLE_ID="com.louishsueh.TaiwanTransit"
APP_GROUP="group.com.louishsueh.TaiwanTransit"

# TEAM_ID 與 DEVICES（UDID → 顯示名稱）放在不進版本控制的 devices.env，範本是 devices.example
typeset -A DEVICES
source "${0:A:h}/devices.env" || exit 1

STATE_DIR="$HOME/Library/Application Support/TaiwanTransitReinstall"
DERIVED="$HOME/Library/Caches/TaiwanTransitReinstall/DerivedData"
PROFILES="$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
APP="$DERIVED/Build/Products/$CONFIG-iphoneos/$SCHEME.app"
LOG="$HOME/Library/Logs/TaiwanTransitReinstall.log"
TITLE="搭車通自動重裝"

HOURS_BETWEEN=20      # 成功一次後，這段時間內不再重裝
RENEW_IF_DAYS_LEFT=6  # 描述檔剩不到幾天就重新申請（7 天期限，等於幾乎每天換新）
WARN_IF_DAYS_LEFT=2   # 手機一直連不到、剩不到幾天時提醒
INSTALL_TRIES=3       # 手機剛連上時常會斷一次，重試就好

mkdir -p "$STATE_DIR" "${LOG:h}"
if [[ -t 1 ]]; then exec > >(tee -a "$LOG") 2>&1; else exec >>"$LOG" 2>&1; fi
export PATH="/usr/bin:/bin:/usr/sbin:/sbin"

now=$(date +%s)
log()    { print -r -- "[$(date '+%F %T')] $*" }
fmt()    { date -r "$1" '+%m/%d %H:%M' }
notify() { osascript -e 'on run a' -e 'display notification (item 2 of a) with title (item 1 of a)' -e 'end run' "$TITLE" "$1" >/dev/null 2>&1 }
# 每小時都會重試，同一種提醒一天只跳一次
notify_daily() {
  local mark="$STATE_DIR/notified-$1"
  [[ -f "$mark" && "$(<"$mark")" == "$(date +%F)" ]] && return
  date +%F >"$mark"
  notify "$2"
}

# 同時只跑一份（手動執行可能撞上排程）
: >>"$STATE_DIR/lock"
zsystem flock -t 0 "$STATE_DIR/lock" || { log "另一份正在執行，略過"; exit 0 }

# 每臺手機一個紀錄檔，內容是「上次安裝時間 到期時間」（epoch 秒）
typeset -a due
typeset -A expiries
for id in ${(k)DEVICES}; do
  last=0 expiry=0
  [[ -f "$STATE_DIR/$id" ]] && read -r last expiry <"$STATE_DIR/$id"
  expiries[$id]=$expiry
  if [[ "${1:-}" == "--force" ]] || (( now - last >= HOURS_BETWEEN * 3600 )); then
    due+=($id)
  fi
done
(( $#due )) || exit 0

# `devicectl device info details` 手機不在時也會回傳快取，不能拿來判斷；要看清單裡的 tunnelState
online_devices() {
  local json="$STATE_DIR/devices.json"
  xcrun devicectl list devices --timeout 30 --json-output "$json" >/dev/null 2>&1 || return
  /usr/bin/python3 -I -c '
import json, sys
for d in json.load(open(sys.argv[1]))["result"]["devices"]:
    state = d.get("connectionProperties", {}).get("tunnelState")
    if state and state != "unavailable":
        print(d.get("hardwareProperties", {}).get("udid"))' "$json" 2>/dev/null
}
online=(${(f)"$(online_devices)"})
typeset -a targets names
for id in $due; do
  if (( ${online[(Ie)$id]} )); then
    targets+=($id)
    names+=("${DEVICES[$id]}")
  elif (( expiries[$id] > 0 && expiries[$id] - now < WARN_IF_DAYS_LEFT * 86400 )); then
    notify_daily "expiry-$id" "${DEVICES[$id]} 上的搭車通 $(fmt ${expiries[$id]}) 到期，請讓手機和 Mac 連同一個 Wi-Fi"
  fi
done
(( $#targets )) || exit 0   # 該裝的手機都不在線上，下一小時再看

log "=== 開始：${(j:、:)names} ==="

# Xcode 被登出 Apple ID 時無法申請描述檔
if ! defaults read com.apple.dt.Xcode DVTDeveloperAccountManagerAppleIDLists 2>/dev/null | grep -q identifier; then
  log "Xcode 沒有登入 Apple ID（Settings → Accounts），略過"
  notify_daily account "Xcode 已登出 Apple ID，請到 Xcode → Settings → Accounts 重新登入"
  exit 1
fi

# 編譯輸出只留最後一次，失敗時才把錯誤寫進 log。$1 是建置目的地
OUT="$STATE_DIR/last-build.txt"
run_xcodebuild() {
  xcodebuild -project "$PROJECT" -scheme "$SCHEME" -configuration "$CONFIG" \
    -destination "$1" -derivedDataPath "$DERIVED" \
    -allowProvisioningUpdates -allowProvisioningDeviceRegistration \
    DEVELOPMENT_TEAM="$TEAM_ID" CODE_SIGN_STYLE=Automatic \
    build -quiet >"$OUT" 2>&1
}
build() {
  run_xcodebuild "$1" && return 0
  # 剛移開舊描述檔時，Xcode 的快取還會指向它，再建置一次就會換成新的
  if grep -q "cannot be found: .*\.mobileprovision" "$OUT"; then
    run_xcodebuild "$1" && return 0
  fi
  grep -E "error:|BUILD FAILED" "$OUT" | tail -30
  return 1
}
appgroup_lapsed() { grep -q "application-groups entitlement" "$OUT" }

# 免費帳號在 Apple 端的 App Group 登記會失效，命令列補不了；
# 但只要 Xcode 開著設好 Team 的專案，它就會自動補登記。在背景開啟，等它完成。
repair_appgroup() {
  local f i
  log "App Group 登記失效，請 Xcode 補登記"
  sed -i '' "s/DEVELOPMENT_TEAM = \"\";/DEVELOPMENT_TEAM = $TEAM_ID;/" "$PROJECT/project.pbxproj"
  open -g -a Xcode "$PROJECT"
  for (( i = 0; i < 12; i++ )); do
    sleep 10
    local good=0
    for f in ${(f)"$(own_profiles)"}; do
      decode_profile "$f" | grep -q "<string>$APP_GROUP</string>" && (( good++ ))
    done
    (( good >= 2 )) && return 0   # App 與小工具各一份
  done
  return 1
}

decode_profile() { security cms -D -i "$1" 2>/dev/null }

# App 與小工具各有一份描述檔，取較早到期的那個
app_expiry() {
  local p t min=0
  for p in "$APP"/embedded.mobileprovision "$APP"/PlugIns/*.appex/embedded.mobileprovision(N); do
    t=$(profile_expiry "$p")
    (( min == 0 || t < min )) && min=$t
  done
  print $min
}

# 這個 App 與小工具目前在 Xcode 裡的描述檔
own_profiles() {
  local f
  for f in "$PROFILES"/*.mobileprovision(N); do
    decode_profile "$f" | grep -qE "<string>$TEAM_ID\.${BUNDLE_ID//./\\.}(\.Widget)?</string>" && print -r -- "$f"
  done
}

profile_expiry() {
  local raw
  raw=$(decode_profile "$1" | plutil -extract ExpirationDate raw - 2>/dev/null) || { print 0; return }
  date -j -u -f '%Y-%m-%dT%H:%M:%SZ' "$raw" +%s 2>/dev/null || print 0
}

# 描述檔移到一旁，Xcode 才會向 Apple 申請新的。
# 申請到的若不能用，就刪掉它、放回原本那份，免得還有效的描述檔也沒了。
#   renew_build <目的地> <剩不到幾天的才換>
OLD_PROFILES="$STATE_DIR/old-profiles"
restore_profiles() {
  local f
  for f in "$OLD_PROFILES"/*.mobileprovision(N); do mv -n "$f" "$PROFILES/"; done
  rm -rf "$OLD_PROFILES"
}
renew_build() {
  local f before=(${(f)"$(own_profiles)"})
  mkdir -p "$OLD_PROFILES"
  for f in $before; do
    (( $(profile_expiry "$f") - now < $2 * 86400 )) && mv "$f" "$OLD_PROFILES/"
  done
  if build "$1"; then rm -rf "$OLD_PROFILES"; return 0; fi
  for f in ${(f)"$(own_profiles)"}; do
    (( ${before[(Ie)$f]} )) || rm -f "$f"   # 只刪這次新申請到的
  done
  restore_profiles
  return 1
}
app_has_device() { decode_profile "$APP/embedded.mobileprovision" | grep -q "<string>$1</string>" }

[[ -d "$OLD_PROFILES" ]] && restore_profiles   # 上次若中途被中斷，先還原

# generic 目的地不需要手機解鎖就能建置
if ! renew_build 'generic/platform=iOS' $RENEW_IF_DAYS_LEFT; then
  log "換新描述檔失敗，改用原本的再試一次"
  if ! build 'generic/platform=iOS' &&
     ! { appgroup_lapsed && repair_appgroup && build 'generic/platform=iOS' }; then
    log "建置失敗，完整輸出：$OUT"
    if appgroup_lapsed; then
      notify_daily appgroup "App Group 登記失效：請開 Xcode，在兩個 target 的 Signing & Capabilities 確認 Team 與 App Groups"
    else
      notify_daily build "建置失敗，手機上的舊版不受影響。請看 $LOG"
    fi
    exit 1
  fi
fi

# 手機在 Apple 端的登記也會失效；少了哪臺就指定它重新建置一次，Xcode 會自動補登記
for id in $targets; do
  app_has_device "$id" && continue
  log "描述檔裡沒有 ${DEVICES[$id]}，重新登記"
  renew_build "id=$id" 365 || build 'generic/platform=iOS'
done

expiry=$(app_expiry)
if (( expiry <= now )); then
  log "描述檔已過期或讀不到，不安裝"
  notify_daily build "描述檔更新失敗，請看 $LOG"
  exit 1
fi

# 簽名若漏了 App Group，App 會改讀另一個儲存區，收藏與金鑰看起來就像全部消失，寧可不裝
if ! codesign -d --entitlements - --xml "$APP" 2>/dev/null | grep -q "<string>$APP_GROUP</string>"; then
  log "簽名缺少 App Group 權限，不安裝"
  notify_daily build "簽名缺少 App Group 權限，為保護收藏資料已停止安裝"
  exit 1
fi

install_to() {
  local id=$1 try out
  for (( try = 1; try <= INSTALL_TRIES; try++ )); do
    out=$(xcrun devicectl device install app --device "$id" "$APP" --timeout 300 2>&1) && return 0
    (( try < INSTALL_TRIES )) && sleep 20
  done
  print -r -- "$out"
  return 1
}

typeset -a ok bad
for id in $targets; do
  name=${DEVICES[$id]}
  if ! app_has_device "$id"; then
    log "$name 登記失敗（可能鎖定或斷線），下一小時再試"
    bad+=($name)
  elif install_to "$id"; then
    print "$(date +%s) $expiry" >"$STATE_DIR/$id"
    log "$name 安裝完成，可用到 $(fmt $expiry)"
    ok+=($name)
  else
    log "$name 安裝失敗（可能鎖定或斷線），下一小時再試"
    bad+=($name)
  fi
done

(( $#ok )) && notify "${(j:、:)ok} 已重新安裝，可用到 $(fmt $expiry)"
(( $#bad == 0 ))
