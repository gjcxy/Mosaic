# -*- coding: utf-8 -*-
"""P1-2 重导辅助：wipe 清库/删索引；upload-test-doc 重传测试文档；status 查计数。"""
import argparse
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
TEST_DOC = HERE / "es_dual_write_test.md"
APP = "http://127.0.0.1:8090"
ES = "http://127.0.0.1:9201"
INDEX = "knowledge"


def run(cmd):
    print("$ " + " ".join(cmd))
    subprocess.run(cmd, check=True)


def wipe():
    run(["docker", "exec", "orchestra", "psql", "-U", "postgres", "-d", "knowledge_db", "-c",
         "TRUNCATE knowledge_chunks; DELETE FROM knowledge_import_record WHERE status='SUCCESS';"])
    run(["curl", "-s", "-X", "DELETE", f"{ES}/{INDEX}"])
    print("已清空 pgvector 块/成功记录并删除 ES 索引；请重启应用触发内置文档重导。")


def upload_test_doc():
    run(["curl", "-s", "-X", "POST", f"{APP}/knowledge/upload",
         "-F", f"file=@{TEST_DOC.as_posix()}"])


def status():
    run(["docker", "exec", "orchestra", "psql", "-U", "postgres", "-d", "knowledge_db", "-c",
         "SELECT count(*) AS chunks FROM knowledge_chunks; "
         "SELECT file_name, status, chunk_count FROM knowledge_import_record ORDER BY file_name;"])
    run(["curl", "-s", f"{ES}/{INDEX}/_count"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["wipe", "upload-test-doc", "status"])
    args = parser.parse_args()
    {"wipe": wipe, "upload-test-doc": upload_test_doc, "status": status}[args.command]()


if __name__ == "__main__":
    main()
