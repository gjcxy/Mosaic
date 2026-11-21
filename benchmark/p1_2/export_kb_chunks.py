# -*- coding: utf-8 -*-
"""从 ES 导出 benchmark/kb_chunks.json（与旧快照同格式）。"""
import json
import sys
import urllib.request
from pathlib import Path

ES = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:9201"
INDEX = sys.argv[2] if len(sys.argv) > 2 else "knowledge"
OUT = Path(sys.argv[3]) if len(sys.argv) > 3 else Path(__file__).resolve().parent.parent / "kb_chunks.json"


def main():
    url = f"{ES}/{INDEX}/_search?size=1000&sort=file_hash:asc,chunk_index:asc"
    with urllib.request.urlopen(url, timeout=30) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    chunks = []
    for hit in data["hits"]["hits"]:
        source = hit["_source"]
        chunk_index = int(source["chunk_index"])
        file_hash = source["file_hash"]
        chunks.append({
            "file_hash": file_hash,
            "chunk_index": str(chunk_index),
            "source_name": source["title"],
            "content": source["content"],
            "heading": source.get("heading", ""),
            "chunkKey": f"{file_hash}_{chunk_index}",
        })
    OUT.write_text(json.dumps({"_meta": {"count": len(chunks)}, "chunks": chunks},
                              ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"已导出 {len(chunks)} 块 -> {OUT}")


if __name__ == "__main__":
    main()
