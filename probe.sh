#!/bin/bash
# StarRange · 宝骏享境实车体检（只读：不安装、不改设置、不重启）
#
# 用途：车机连着 ADB 时跑一条命令，把 StarRange 用到的车辆信号、屏幕参数、包名、设置键
#       一次性抓下来存成报告。之后离线就能对照判断哪些信号享境有、量程对不对、界面怎么改。
#
# 用法（Git Bash）：
#   bash probe.sh                 # 默认设备 172.20.10.10:5555
#   bash probe.sh 172.20.10.10:5555
#   ADB=/path/to/adb bash probe.sh
# 输出目录：probe/<时间戳>/  （终端里会打印结论摘要）
set -uo pipefail
cd "$(dirname "$0")"

ADB="${ADB:-C:/Users/yyheh/.workbuddy/binaries/platform-tools/platform-tools/adb.exe}"
DEV="${1:-172.20.10.10:5555}"
OUT="probe/$(date +%Y%m%d-%H%M%S)"
unit() { "$ADB" -s "$DEV" "$@"; }

# ---------- 0. 连接检查 ----------
"$ADB" start-server >/dev/null 2>&1
state="$("$ADB" -s "$DEV" get-state 2>&1 | tr -d '\r')"
if [[ "$state" != "device" ]]; then
  "$ADB" connect "$DEV" >/dev/null 2>&1
  state="$("$ADB" -s "$DEV" get-state 2>&1 | tr -d '\r')"
fi
if [[ "$state" != "device" ]]; then
  echo "❌ 车机不在线（$DEV：$state）"
  echo "   请确认：车辆已通电 → 车机连上手机热点 → 电脑连同一热点"
  echo "   然后手动执行： \"$ADB\" connect $DEV   再重跑本脚本"
  exit 1
fi
mkdir -p "$OUT"
echo "✅ 车机在线，报告目录：$OUT"
echo

# ---------- 1. 设备与系统参数 ----------
unit shell 'getprop' 2>/dev/null | tr -d '\r' \
  | grep -E '^\[(ro\.build\.version\.customer|ro\.build\.display\.id|ro\.build\.fingerprint|ro\.build\.version\.sdk|ro\.board\.platform|ro\.product\.model|ro\.product\.device|ro\.product\.name|ro\.build\.version\.incremental|ro\.build\.type|persist\.sys\.locale|persist\.vendor\.sgmw\.vehicle\.model|ro\.sgmw\..*|persist\.sgmw\..*|persist\.vendor\..*sgmw.*|ro\.vendor\..*sgmw.*)\]' \
  > "$OUT/device_props.txt"
echo "=== 1. 设备身份 ==="
cat "$OUT/device_props.txt"
echo

# ---------- 2. 屏幕参数 ----------
{
  echo "### wm size"; unit shell wm size 2>&1 | tr -d '\r'
  echo "### wm density"; unit shell wm density 2>&1 | tr -d '\r'
  echo "### overridden"; unit shell wm size 2>&1 | grep -i override | tr -d '\r'
  echo "### window displays"; unit shell dumpsys window displays 2>/dev/null | tr -d '\r' | grep -E "Display: mDisplayId|init=|cur=|app=|rot=|mRotation|statusBar|navigationBar|mBaseDisplayInfo|density" | head -60
  echo "### systemui / launcher 窗口"; unit shell dumpsys window windows 2>/dev/null | tr -d '\r' | grep -E "Window\{|mFrame=|mAttrs=" | grep -iE "statusbar|launcher|navigationbar|dock|window\{" | head -40
} > "$OUT/screen.txt" 2>&1
echo "=== 2. 屏幕（详见 $OUT/screen.txt 前两行）==="
head -6 "$OUT/screen.txt"
echo

# ---------- 3. 车辆信号（VHAL 原始 dump） ----------
candidates="$(unit shell lshal 2>/dev/null | tr -d '\r' | grep -iE "automotive\.vehicle|IVehicle" | awk '{print $1}')"
: > "$OUT/vehicle_services.txt"
for svc in $candidates; do
  echo "service = $svc" >> "$OUT/vehicle_services.txt"
done
if [[ -z "$candidates" ]]; then
  # 退一步：不带过滤器再试一次常见的 AIDL / HIDL 名
  for svc in android.hardware.automotive.vehicle@2.0::IVehicle/default \
             android.hardware.automotive.vehicle.IVehicle/default \
             android.hardware.automotive.vehicle@2.1::IVehicle/default; do
    if unit shell "lshal debug $svc" >/dev/null 2>&1; then candidates="$candidates $svc"; fi
  done
fi
: > "$OUT/vehicle_dump.txt"
for svc in $candidates; do
  echo "#### lshal debug $svc" >> "$OUT/vehicle_dump.txt"
  unit shell "lshal debug $svc" 2>&1 | tr -d '\r' >> "$OUT/vehicle_dump.txt"
done
echo "=== 3. 车辆服务 ==="
if [[ -s "$OUT/vehicle_services.txt" ]]; then cat "$OUT/vehicle_services.txt"; else echo "（lshal 里没找到 vehicle 服务，见 $OUT/vehicle_dump.txt 的错误信息）"; fi
echo "    dump 行数：$(wc -l < "$OUT/vehicle_dump.txt")"
echo

# ---------- 4. 已知信号逐条对照 ----------
# 格式：ID|名称|期望（旧车量程/条件）
SIGNALS=(
"557842502|档位 GEAR|0~14（P=10 D=12 N=13 R=14）"
"557842458|发动机运行 ENGINE_RUN_ACTIVE（享境 PHEV，1=运行，HEV 判定用）|0~3"
"559939613|发动机转速 ENGINE_SPEED（享境 PHEV，≥500 rpm 视为 HEV，HEV 判定用）|0~12000"
"557842531|驻车确认位（install.sh 检查用）|0"
"559940320|车速 km/h（享境已确认可用）|0~400"
"559939673|仪表纯电续航 EV_REMAINING_ODOMETER|0~250（享境；星光 700，超上限会被丢弃）"
"559939738|总里程 odo|0~2000000"
"559939647|仪表电量 SOC % POWER_BATTERY_SOC|0~100"
"559939602|精确电量 SOC（0.1%）|0~100，与仪表值差 ≤3"
"557842587|读值门槛开关|必须为 0，否则不读后面所有信号"
"559939601|BMS 可用电量 availableKwh|0~120，且 ≤ 额定×1.05"
"559939605|额定电量 ratedKwh|10~120"
"559939700|近50km平均电耗 AVERAGE_POWER_CONSUMPTION_50KM（VHAL 枚举名确认，非油耗）|0.1~99.9"
"559939761|仪表平均油耗 AVERAGE_FUEL_CONSUMPTION_IC（享境 PHEV）|0~50 L/100km"
"559939760|仪表燃油续航 DISTANCE_TO_EMPTY_IC（享境 PHEV）|0~2000 km"
"559941251|油量百分比 FUEL_LEVEL_PERCENT（享境 PHEV）|0~100 %"
"557844098|油量有效位 FUEL_LEVEL_PERCENT_VALIDITY（=1 表示无效）|0"
"559939598|电池电流/功率分量①（×559939600÷1000=kW）|-900~900"
"559939600|电池电压/功率分量②|100~600"
"559939606|放电累计 discharge|0~10000"
"559939607|回收累计 recovery|0~10000"
"557842451|充电状态 chargeState|0~3（1或3=在充电，2=充满）"
"557842501|充电指示灯 chargeLamp|0~2（1=在充电）"
"557842559|充放电状态 cc|0~3（2=在充电）"
"557842445|读功率门槛①（与 447 都为 0 才读功率）|期望 0"
"557842447|读功率门槛②|期望 0"
"557843376|状态栏辅助图标①|0~7"
"557843377|状态栏辅助图标②|0~7"
"557843381|状态栏辅助图标③|0~7"
"557843380|状态栏辅助图标④|0~7"
)

{
  echo "信号ID        含义 → 享境实测值        期望"
  echo "---------------------------------------------------------------------------"
} | tee -a "$OUT/signals.txt"

for row in "${SIGNALS[@]}"; do
  IFS='|' read -r id name expect <<< "$row"
  line="$(grep -F "prop = $id," "$OUT/vehicle_dump.txt" | tail -1 || true)"
  if [[ -z "$line" ]]; then
    echo "$id  $name → ❌ 不存在        【期望 $expect】" | tee -a "$OUT/signals.txt"
    continue
  fi
  status="$(echo "$line" | grep -oE 'status = [A-Z_]+' | head -1 | awk '{print $3}')"
  num="$(echo "$line" | grep -oE '\{[^}]*\}' | tail -1 | tr -d '{}' | tr -d ' \r')"
  if [[ "$status" == "AVAILABLE" ]]; then
    echo "$id  $name → ✅ $num        【期望 $expect】" | tee -a "$OUT/signals.txt"
  else
    echo "$id  $name → ⚠ ${status:-?} $num        【期望 $expect】" | tee -a "$OUT/signals.txt"
  fi
done
echo

# ---------- 5. 包名 / 设置键（软件里写死的星光专有名字，看享境有没有） ----------
{
  echo "### 相关包名（pm list packages）"
  unit shell pm list packages 2>/dev/null | tr -d '\r' | grep -iE "sgmw|starlight|starrange|launcher|theme|btservice|bluetooth|phone|voice|aispeech|iflytek|navi|amap" | sort
  echo
  echo "### 我们自己相关的包是否已装"
  unit shell pm list packages 2>/dev/null | tr -d '\r' | grep -iE "starrange|stardash|starcluster" || echo "（未安装 StarRange/StarDash/Cluster）"
  echo
  echo "### Settings.Global 里软件关注的键"
  for k in start_launcher_page launcher_edit_mode avm_state gear_state isInApaActivity \
           VOICE_IS_WAKE_UP VOICE_UI_IS_SHOWING hide_voice_systemuibar; do
    printf '%-28s = %s\n' "$k" "$(unit shell settings get global "$k" 2>&1 | tr -d '\r')"
  done
  echo
  echo "### 桌面 launcher 是谁（mCurrentFocus / 默认 HOME）"
  unit shell dumpsys activity activities 2>/dev/null | tr -d '\r' | grep -iE "mResumedActivity|topResumedActivity" | head -5
  unit shell cmd package resolve-activity --brief -c android.intent.category.HOME 2>/dev/null | tr -d '\r' | tail -2
} > "$OUT/packages_settings.txt" 2>&1
echo "=== 5. 包名与设置键（详见 $OUT/packages_settings.txt）==="
sed -n '1,25p' "$OUT/packages_settings.txt"
echo

# ---------- 6. 额外：车机服务里能看到的属性名（供找“发动机是否工作”之类的候选信号） ----------
unit shell dumpsys car_service 2>/dev/null | tr -d '\r' | grep -iE "property|0x21" | head -120 > "$OUT/car_service_props.txt" 2>&1 || true
echo "=== 6. car_service 属性线索：$(wc -l < "$OUT/car_service_props.txt") 行 ==="
echo
echo "全部抓完了，报告在：$OUT/"
echo "把这个目录打包发回来即可（里面没有账号/位置等隐私信息，只有信号数值和屏参）。"
