"""STOMP-over-WebSocket 冒烟客户端：同一连接发两轮消息，验证 Redis 短期记忆闭环。
用法: python ws_memory_smoke.py "第一轮问题" "第二轮问题" [每轮超时秒]
"""
import json
import sys
import time
import websocket

WS_URL = "ws://localhost:8091/bs-dialog-websocket"


def stomp_send(ws, cmd, headers, body=""):
    frame = cmd + "\n"
    for k, v in headers.items():
        frame += f"{k}:{v}\n"
    frame += "\n" + body + "\x00"
    ws.send(frame)


def one_round(ws, text, timeout_s):
    print(f"\n=== SEND: {text} ===")
    body = json.dumps({"type": "client", "text": text})
    stomp_send(ws, "SEND",
               {"destination": "/app/enhanced-dialog", "content-type": "application/json"}, body)
    deadline = time.time() + timeout_s
    last = ""
    while time.time() < deadline:
        ws.settimeout(deadline - time.time())
        try:
            data = ws.recv()
        except Exception:
            break
        text_part = data.replace("\x00", "").strip()
        if text_part:
            last = text_part[-150:]
            print("<<", text_part[:150].replace("\n", " "))
        if "任务流程结束" in text_part:
            break
    return last


def main():
    q1 = sys.argv[1] if len(sys.argv) > 1 else "你好，介绍一下你自己"
    q2 = sys.argv[2] if len(sys.argv) > 2 else "基于上轮对话，总结系统的核心技术"
    timeout_s = int(sys.argv[3]) if len(sys.argv) > 3 else 240

    ws = websocket.create_connection(
        WS_URL, timeout=30, header=["Sec-WebSocket-Protocol: v12.stomp"])
    stomp_send(ws, "CONNECT", {"accept-version": "1.2", "heart-beat": "0,0"})
    print("CONNECTED:", ws.recv()[:100].replace("\x00", ""))
    stomp_send(ws, "SUBSCRIBE", {"id": "sub-0", "destination": "/user/queue/dialog"})
    time.sleep(0.5)

    one_round(ws, q1, timeout_s)
    time.sleep(2)
    one_round(ws, q2, timeout_s)
    ws.close()
    print("\nDONE")


if __name__ == "__main__":
    main()
