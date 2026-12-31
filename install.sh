#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
DEV="${1:?用法：./install.sh <车机IP:端口>}"
P=com.sgmwstarlight.starrange
# Windows Git Bash 里 adb 通常不在 PATH，默认指向本机 platform-tools；可用 ADB=... 覆盖
ADB="${ADB:-$(command -v adb || echo C:/Users/yyheh/.workbuddy/binaries/platform-tools/platform-tools/adb.exe)}"
unit() { "$ADB" -s "$DEV" "$@"; }
# 559940320 is the live ABS speed. 559939745 stays 0 on this car even while driving.
check_parked() {
  local snapshot
  snapshot=$(unit shell 'lshal debug android.hardware.automotive.vehicle@2.0::IVehicle/default | grep -E "prop = (557842502|557842531|559940320),"')
  for pair in '557842502 10' '557842531 0' '559940320 0.000000'; do
    echo "$snapshot" | grep "prop = ${pair% *}, .status = AVAILABLE," | tail -1 | grep -Fq "[1]{${pair#* }}" || {
      echo "未确认有效 P 挡和零车速，暂停安装。" >&2
      return 1
    }
  done
}
(cd dist && { command -v sha256sum >/dev/null && sha256sum -c SHA256SUMS || shasum -a 256 -c SHA256SUMS; })
"$ADB" connect "$DEV"
# 车型白名单：原版只认 510C（星光）。这里按 StarDash 在享境实车验证过的判据放开：
#   persist.vendor.sgmw.vehicle.model 以 510C（星光）或 Q20000（宝骏享境）开头。
# 仍不匹配时打印实际值，并给出 STARRANGE_FIRMWARE 覆盖入口（用于新固件）。
MODEL="$(unit shell getprop persist.vendor.sgmw.vehicle.model | tr -d '\r')"
CUSTOMER="$(unit shell getprop ro.build.version.customer | tr -d '\r')"
MODEL_OK=0
for prefix in ${STARRANGE_MODEL:-510C Q20000}; do
  case "$MODEL" in "$prefix"*) MODEL_OK=1;; esac
done
for prefix in ${STARRANGE_FIRMWARE:-510C F710C Q20000}; do
  case "$CUSTOMER" in "$prefix"*) MODEL_OK=1;; esac
done
[[ -n "${STARRANGE_FORCE:-}" ]] && MODEL_OK=1
if [[ "$MODEL_OK" != 1 ]]; then
  echo "未确认车型（persist.vendor.sgmw.vehicle.model='$MODEL'，ro.build.version.customer='$CUSTOMER'），未安装。" >&2
  echo "  确认这台车就是目标车型后，可执行：STARRANGE_FORCE=1 bash install.sh $DEV" >&2
  exit 1
fi
check_parked
unit install -r dist/StarRange.apk
check_parked
sleep 2
if ! unit shell dumpsys activity service "$P/.RangeService" | grep -Fq "SERVICE $P/.RangeService "; then
  unit shell am start -n "$P/.MainActivity" --ez start true
  sleep 2
fi
unit shell dumpsys activity service "$P/.RangeService"
