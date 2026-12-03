#!/usr/bin/env bash
# =============================================================================
# 并发接单压测：同一司机同时接 N 张订单，验证 uniq_active_driver 唯一索引
# -----------------------------------------------------------------------------
# 用法（Git Bash）：
#   cd /d/code/cityflow
#   bash docs/scripts/loadtest-concurrent-accept.sh > docs/loadtest-result.txt 2>&1
#
# 前置：
#   1. registry(8761) / driver(8082) / trip(8085) 都在跑
#   2. 司机 2007 当前空闲（active_driver_id 为 null）
#   3. Redis GEO 里 2007 离上车点最近，保证每单都派给他
#
# 原理：
#   dispatch 只写 dispatch_record，不占用 active_driver_id。
#   所以 2007 在「派单中但未接单」的状态下，可以同时被派到多张单。
#   然后并发接单时，第一条 UPDATE 写 active_driver_id=2007 成功，
#   其余的触发唯一索引冲突 → 409。
# =============================================================================

set -uo pipefail

BASE="http://localhost:8085"
DRIVER=2007
COUNT=10

echo "=============================================="
echo " 并发接单压测"
echo " 订单数: $COUNT"
echo " 司机:   $DRIVER"
echo " 服务:   $BASE"
echo "=============================================="
echo ""

# ---------------------------------------------------------------------------
# 阶段 1：准备订单并逐单派给同一个司机
#
# 请求体全部用 ASCII：地址写成英文。
# 原因：脚本可能在 PowerShell → bash.exe → curl 这条链上被多层代码页转码，
# 中文会变成非法字节，服务端 JSON 解析失败直接 500。
# 地址字段不参与任何业务判断，用英文不影响压测结论。
# ---------------------------------------------------------------------------
IDS=()

BODY='{"passengerId":1002,"cityId":1,"originLng":116.404,"originLat":39.915,"originAddress":"Qianmen","destLng":116.434,"destLat":39.908,"destAddress":"Jianguomen"}'

for i in $(seq 1 "$COUNT"); do
  RESP=$(curl -s --max-time 10 -X POST "$BASE/trips" \
    -H "Content-Type: application/json" \
    -H "Accept: application/json" \
    --data-raw "$BODY")

  ID=$(echo "$RESP" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)

  if [ -z "$ID" ]; then
    echo "[失败] 建单出错: $RESP"
    continue
  fi

  DISPATCH=$(curl -s --max-time 10 -X POST "$BASE/trips/$ID/dispatch")
  DISPATCHED_DRIVER=$(echo "$DISPATCH" | grep -o '"driverId":[0-9]*' | head -1 | cut -d: -f2)

  if [ "$DISPATCHED_DRIVER" != "$DRIVER" ]; then
    echo "[警告] 订单 $ID 派给了司机 $DISPATCHED_DRIVER，不是 $DRIVER"
    echo "       派单响应: $DISPATCH"
    continue
  fi

  IDS+=("$ID")
  echo "[准备完成] 订单 $ID 已派给司机 $DRIVER"
done

TOTAL=${#IDS[@]}

echo ""
echo "准备完成 $TOTAL 张订单，全部派给司机 $DRIVER"
echo ""

if [ "$TOTAL" -eq 0 ]; then
  echo "[中止] 没有可用的订单，检查服务是否正常"
  exit 1
fi

# ---------------------------------------------------------------------------
# 阶段 2：并发接单
# ---------------------------------------------------------------------------
echo "=============================================="
echo " 开始并发接单（-$TOTAL 并发）"
echo "=============================================="

RESULT_FILE="./docs/loadtest-raw.tmp"
: > "$RESULT_FILE"

printf '%s\n' "${IDS[@]}" | xargs -P "$TOTAL" -I{} sh -c \
  'curl -s -o /dev/null --max-time 15 -w "trip={} http=%{http_code} time=%{time_total}s\n" \
   -X POST "'"$BASE"'/trips/{}/accept" \
   -H "Content-Type: application/json" \
   -d "{\"driverId\":'"$DRIVER"'}"' | tee "$RESULT_FILE"

echo ""
echo "=============================================="
echo " 统计"
echo "=============================================="

SUCCESS=$(grep -c 'http=200' "$RESULT_FILE" || true)
CONFLICT=$(grep -c 'http=409' "$RESULT_FILE" || true)
FORBIDDEN=$(grep -c 'http=403' "$RESULT_FILE" || true)
OTHER=$(grep -vc 'http=200\|http=409\|http=403' "$RESULT_FILE" || true)

echo "请求总数:   $TOTAL"
echo "成功 200:   $SUCCESS   ← 必须等于 1"
echo "冲突 409:   $CONFLICT  ← 应该等于 $((TOTAL - 1))"
echo "越权 403:   $FORBIDDEN ← 应该是 0"
echo "其他:       $OTHER     ← 应该是 0"
echo ""

if [ "$SUCCESS" -eq 1 ]; then
  echo ">>> 结论：唯一索引生效，同一司机只占住了 1 张单 <<<"
else
  echo ">>> 异常：成功数为 $SUCCESS，预期 1。唯一索引可能未生效！ <<<"
fi

echo ""
echo "订单ID列表（用于数据库核对）："
printf '%s\n' "${IDS[@]}" | paste -sd ',' -
