"""STOMP-over-WebSocket 取消冒烟客户端：任务运行中发送停止请求，验证协作式取消闭环。
预期时序：收到受理回执 status「已收到停止请求…」→ 任务在下一边界停止 → status「任务已取消」+ end「任务流程结束」；
取消后不应再出现 type=result 的报告产物推送。
用法: python ws_cancel_smoke.py "研究任务" [发送取消前等待秒数, 默认 8]
"""
import json
import sys
import time
import websocket

WS_URL = "ws://localhost:8090/bs-dialog-websocket"


def stomp_send(ws, cmd, headers, body=""):
    frame = cmd + "\n"
    for k, v in headers.items():
        frame += f"{k}:{v}\n"
    frame += "\n" + body + "\x00"
    ws.send(frame)


def main():
    task = sys.argv[1] if len(sys.argv) > 1 else "调研 2026 年 AI 智能体发展趋势并生成报告"
    cancel_after_s = int(sys.argv[2]) if len(sys.argv) > 2 else 8

    ws = websocket.create_connection(
        WS_URL, timeout=30, header=["Sec-WebSocket-Protocol: v12.stomp"])
    stomp_send(ws, "CONNECT", {"accept-version": "1.2", "heart-beat": "0,0"})
    print("CONNECTED:", ws.recv()[:100].replace("\x00", ""))
    stomp_send(ws, "SUBSCRIBE", {"id": "sub-0", "destination": "/user/queue/dialog"})
    time.sleep(0.5)

    body = json.dumps({"type": "client", "text": task})
    print(f"\n=== SEND task: {task} ===")
    stomp_send(ws, "SEND",
               {"destination": "/app/enhanced-dialog", "content-type": "application/json"}, body)

    # 等待任务跑起来（收到首批 thinking/status/stream 后发送停止请求）
    deadline = time.time() + cancel_after_s
    seen_start = False
    while time.time() < deadline:
        ws.settimeout(deadline - time.time())
        try:
            data = ws.recv()
        except Exception:
            break
        text_part = data.replace("\x00", "").strip()
        if text_part:
            print("<<", text_part[:150].replace("\n", " "))
            seen_start = True
        if seen_start and '"type": "stream"' in text_part:
            break  # 已有生成内容在流式推送，是最佳取消时机

    print("\n=== SEND cancel ===")
    stomp_send(ws, "SEND", {"destination": "/app/enhanced-cancel", "content-type": "application/json"}, "{}")

    frames = []
    end_deadline = time.time() + 30
    while time.time() < end_deadline:
        ws.settimeout(end_deadline - time.time())
        try:
            data = ws.recv()
        except Exception:
            break
        text_part = data.replace("\x00", "").strip()
        if not text_part:
            continue
        print("<<", text_part[:150].replace("\n", " "))
        frames.append(text_part)
        if "任务流程结束" in text_part:
            break

    ws.close()
    joined = "\n".join(frames)
    cancelled = "任务已取消" in joined
    print("\n取消已生效" if cancelled else "\n!! 未观察到取消收尾（超时或任务先于取消结束）")
    return 0 if cancelled else 1


if __name__ == "__main__":
    sys.exit(main())
