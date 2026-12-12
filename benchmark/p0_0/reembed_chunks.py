"""用新 embedding 模型原地重嵌入 knowledge_chunks，生成 UPDATE SQL。

用法: python -I reembed_chunks.py <chunks.csv> <out.sql>
CSV 列: id, content
"""
import csv
import json
import os
import sys
import time
import urllib.error
import urllib.request

API = "https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings"
MODEL = "qwen3.7-text-embedding-flash"
DIM = 1024
BATCH = 8
KEY = os.environ.get("DASH_SCOPE_API_KEY")

if not KEY:
    sys.exit("DASH_SCOPE_API_KEY 未设置")


def embed(texts):
    body = json.dumps(
        {"model": MODEL, "input": texts, "dimensions": DIM, "encoding_format": "float"},
        ensure_ascii=False,
    ).encode("utf-8")
    req = urllib.request.Request(
        API,
        data=body,
        headers={"Authorization": f"Bearer {KEY}", "Content-Type": "application/json"},
    )
    last = None
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
            return [item["embedding"] for item in payload["data"]]
        except urllib.error.HTTPError as e:
            last = f"HTTP {e.code}: {e.read().decode('utf-8', 'replace')[:300]}"
        except Exception as e:  # noqa: BLE001
            last = repr(e)
        time.sleep(1.5 * (attempt + 1))
    raise RuntimeError(last)


def main():
    rows = list(csv.reader(open(sys.argv[1], encoding="utf-8")))
    updates = []
    for start in range(0, len(rows), BATCH):
        batch = rows[start:start + BATCH]
        vectors = embed([r[1] for r in batch])
        if len(vectors) != len(batch):
            raise RuntimeError("embedding 返回条数与请求不一致")
        for (chunk_id, _), vector in zip(batch, vectors):
            if len(vector) != DIM:
                raise RuntimeError(f"chunk {chunk_id} 维度 {len(vector)} != {DIM}")
            literal = "[" + ",".join(repr(float(x)) for x in vector) + "]"
            updates.append(
                f"UPDATE knowledge_chunks SET embedding = '{literal}'::vector WHERE id = {int(chunk_id)};"
            )
        print(f"embedded {min(start + BATCH, len(rows))}/{len(rows)}", flush=True)
    with open(sys.argv[2], "w", encoding="utf-8") as f:
        f.write("\n".join(updates) + "\n")
    print(f"wrote {sys.argv[2]} updates={len(updates)}")


if __name__ == "__main__":
    main()
