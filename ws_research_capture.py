"""P0-0 基线采集客户端：发送研究任务，把全部 STOMP 消息落 JSONL。

用法:
    python ws_research_capture.py [任务文本] [超时秒] [输出文件]

默认任务与 2026-11-16 追踪一致：
    “分析 2025-2026 年 AI 发展状况，解释发展迅速的原因，制作成报告”
"""
import json
import sys
import time
from datetime import datetime, timezone

import websocket

# Windows 控制台默认 GBK，打印中文/¥等字符会 UnicodeEncodeError；
# 采集期间任何异常都会断开 WebSocket，触发服务端“断线即取消”，所以输出必须容错。
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

WS_URL = "ws://localhost:8090/bs-dialog-websocket"
DEFAULT_TASK = "分析 2025-2026 年 AI 发展状况，解释发展迅速的原因，制作成报告"


def say(*args, **kwargs):
    try:
        print(*args, **kwargs)
    except UnicodeEncodeError:
        print(*(str(a).encode("ascii", "replace").decode("ascii") for a in args), **kwargs)


def now():
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="milliseconds")


def stomp_send(ws, cmd, headers, body=""):
    frame = cmd + "\n"
    for k, v in headers.items():
        frame += f"{k}:{v}\n"
    frame += "\n" + body + "\x00"
    ws.send(frame)


def parse_frame(raw):
    raw = raw.replace("\x00", "")
    head, _, body = raw.partition("\n\n")
    lines = head.split("\n")
    cmd = lines[0] if lines else ""
    headers = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            headers[k] = v
    return cmd, headers, body


def main():
    task = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_TASK
    timeout_s = int(sys.argv[2]) if len(sys.argv) > 2 else 3600
    stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    out_path = sys.argv[3] if len(sys.argv) > 3 else f"benchmark/p0_0/capture_{stamp}.jsonl"
    conversation_id = f"p0-baseline-{stamp}"

    ws = websocket.create_connection(
        WS_URL, timeout=30, header=["Sec-WebSocket-Protocol: v12.stomp"])
    stomp_send(ws, "CONNECT", {"accept-version": "1.2", "heart-beat": "0,0"})
    connected = ws.recv()
    say(now(), "CONNECTED", connected.replace("\x00", "")[:120], flush=True)
    stomp_send(ws, "SUBSCRIBE", {"id": "sub-0", "destination": "/user/queue/dialog"})
    time.sleep(0.5)

    payload = json.dumps(
        {"type": "client", "text": task, "conversationId": conversation_id},
        ensure_ascii=False)
    stomp_send(ws, "SEND",
               {"destination": "/app/enhanced-dialog",
                "content-type": "application/json;charset=utf-8"},
               payload)
    say(now(), "SENT", conversation_id, task, flush=True)

    deadline = time.time() + timeout_s
    count = 0
    done = False
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(json.dumps(
            {"ts": now(), "direction": "sent", "conversationId": conversation_id, "task": task},
            ensure_ascii=False) + "\n")
        f.flush()
        while time.time() < deadline:
            ws.settimeout(min(60, max(1, deadline - time.time())))
            try:
                data = ws.recv()
            except websocket.WebSocketTimeoutException:
                say(now(), "waiting...", flush=True)
                continue
            except Exception as e:
                say(now(), "RECV ERROR", repr(e), flush=True)
                break
            if not data:
                continue
            cmd, headers, body = parse_frame(data)
            count += 1
            f.write(json.dumps(
                {"ts": now(), "direction": "recv", "cmd": cmd, "headers": headers, "body": body},
                ensure_ascii=False) + "\n")
            f.flush()
            say(now(), f"#{count}", body.replace("\n", " ")[:160], flush=True)
            if "任务流程结束" in body:
                done = True
                break
    ws.close()
    say(now(), f"DONE={done} messages={count} out={out_path}", flush=True)
    return 0 if done else 2


if __name__ == "__main__":
    sys.exit(main())
