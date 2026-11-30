#!/usr/bin/env python3
"""仁跃入口模板与隔离真实 Nginx 验收，不连接远端站点。

设计：docs/superpowers/specs/2026-10-23-renyue-independent-callback-routing-design.md#53-入口测试。
静态合同：python3 script/test/test_renyue_callback_nginx.py --static-only
真实运行：NGINX_BINARY=/path/to/nginx python3 script/test/test_renyue_callback_nginx.py
未指定 NGINX_BINARY 时使用 PATH 中的 nginx，不自动下载/安装。
"""
import argparse
import http.client
import http.server
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
import uuid

ROOT = Path(__file__).resolve().parents[2]
TEMPLATE = ROOT / "script/deploy/supplyhub-test/nginx/supplyhubtest.qihaofu.cn.conf"
PREFIX = "/callbacks/suppliers/renyue"
REGEX = r"^/callbacks/suppliers/renyue/[1-9][0-9]{0,18}$"


def command(*args):
    result = subprocess.run(args, text=True, capture_output=True, timeout=25)
    if result.returncode:
        raise RuntimeError(f"{args[0]}执行失败：{result.stderr.strip() or result.stdout.strip()}")
    return result


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class TemplateContractTest(unittest.TestCase):
    def test_sz_card_uses_independent_post_route(self):
        text = TEMPLATE.read_text()
        root = '/callbacks/suppliers/sz-card'
        pattern = '^' + root + '/[1-9][0-9]{0,18}$'
        match = re.search(r'location ~ "' + re.escape(pattern) + r'" \{(.*?)\n    \}', text, re.S)
        self.assertIsNotNone(match)
        for value in ('if ($request_method != POST) { return 405; }', 'client_max_body_size 1m;',
                      'proxy_pass http://172.19.64.105:59080;', 'proxy_intercept_errors off;', 'access_log off;'):
            self.assertIn(value, match.group(1))
        self.assertRegex(text, r'location ' + root + r'\s*\{\s*access_log off;\s*return 404;\s*\}')

    def test_exact_post_route_preserves_upstream_uri(self):
        text = TEMPLATE.read_text()
        # 引号保护花括号，真实语法验证另由 nginx -t 执行。
        match = re.search(r'location ~ "' + re.escape(REGEX) + r'" \{(.*?)\n    \}', text, re.S)
        self.assertIsNotNone(match, "缺少受控仁跃正则入口")
        block = match.group(1)
        for value in ('if ($request_method != POST) { return 405; }', 'client_max_body_size 1m;',
                      'proxy_pass http://172.19.64.105:59080;', 'proxy_intercept_errors off;'):
            self.assertIn(value, block)
        self.assertNotIn('rewrite', block)

    def test_invalid_path_fallback_does_not_suppress_regex(self):
        text = TEMPLATE.read_text()
        self.assertRegex(text, r'location /callbacks/suppliers/renyue\s*\{\s*return 404;\s*\}')
        self.assertNotIn('location ^~ /callbacks/suppliers/renyue', text)


class LiveNginxTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="renyue-nginx-")
        cls.addClassCleanup(cls.temp.cleanup)
        work = Path(cls.temp.name)
        (work / "logs").mkdir()
        cls.requests = queue.Queue()
        cls.reply = (200, "text/plain", b"success")

        class Recorder(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
                cls.requests.put((self.path, self.headers, body))
                status, content_type, data = cls.reply
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args):
                pass

        cls.binary = os.environ.get("NGINX_BINARY") or shutil.which("nginx")
        if not cls.binary:
            raise RuntimeError("缺少Nginx程序，请用NGINX_BINARY指定本机或临时编译的程序；静态通过不替代真实验收")
        cls.upstream = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Recorder)
        cls.addClassCleanup(cls.upstream.server_close)
        threading.Thread(target=cls.upstream.serve_forever, daemon=True).start()
        cls.addClassCleanup(cls.upstream.shutdown)
        upstream = f"http://127.0.0.1:{cls.upstream.server_port}"
        cls.https_port = port()
        command("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                "-subj", "/CN=localhost", "-keyout", str(work / "key.pem"), "-out", str(work / "cert.pem"))
        conf_root = str(work)
        site = TEMPLATE.read_text().replace("http://172.19.64.105:59080", upstream)
        site = site.replace("/usr/local/nginx/conf/certs/qihaofu.cn.pem", conf_root + "/cert.pem")
        site = site.replace("/usr/local/nginx/conf/certs/qihaofu.cn.key", conf_root + "/key.pem")
        site = site.replace("listen 80;", f"listen 127.0.0.1:{port()};")
        site = site.replace("listen 443 ssl;", f"listen 127.0.0.1:{cls.https_port} ssl;")
        config = ("pid /tmp/renyue-nginx-" + uuid.uuid4().hex + ".pid;\nerror_log stderr;\nevents {}\nhttp {\n"
                  "access_log off;\nmap $http_upgrade $connection_upgrade { default upgrade; '' close; }\n" + site + "\n}\n")
        (work / "nginx.conf").write_text(config)
        evidence = os.environ.get("NGINX_TEST_ARTIFACT_DIR")
        if evidence:
            destination = Path(evidence)
            destination.mkdir(parents=True, exist_ok=True)
            (destination / "nginx.conf").write_text(config)
        print(command(cls.binary, "-v").stderr.strip(), flush=True)
        print(command(cls.binary, "-p", str(work), "-c", str(work / "nginx.conf"), "-t").stderr.strip(), flush=True)
        cls.process = subprocess.Popen([cls.binary, "-p", str(work), "-c", str(work / "nginx.conf"), "-g", "daemon off;"],
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        cls.addClassCleanup(cls.stop_process)
        deadline = time.monotonic() + 10
        while True:
            try:
                with socket.create_connection(("127.0.0.1", cls.https_port), timeout=1):
                    break
            except OSError:
                if time.monotonic() >= deadline:
                    raise RuntimeError("隔离Nginx未在10秒内启动")
                time.sleep(0.05)

    @classmethod
    def stop_process(cls):
        cls.process.terminate()
        try:
            cls.process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            cls.process.kill()
            cls.process.wait(timeout=5)

    def request(self, method, path, body=b"", headers=None):
        connection = http.client.HTTPSConnection("127.0.0.1", self.https_port, timeout=5,
                                                 context=ssl._create_unverified_context())
        try:
            connection.request(method, path, body=body, headers=headers or {})
            response = connection.getresponse()
            return response.status, response.getheader("Content-Type"), response.read()
        finally:
            connection.close()

    def test_post_preserves_path_body_headers_and_ack(self):
        path = PREFIX + "/9223372036854775807"
        body = b"StoreNo=SYNTHETIC&ReturnSign=a%2Bb%26c%3D&RechargeStatus=2"
        headers = {"Host": "supplyhubtest.qihaofu.cn", "Content-Type": "application/x-www-form-urlencoded", "trace-id": "synthetic-trace"}
        for reply in [(200, "text/plain", b"success"),
                      (200, "text/plain", b"fail"),
                      (503, "application/json", b'{"code":"UNAVAILABLE"}')]:
            type(self).reply = reply
            self.assertEqual(self.request("POST", path, body, headers), reply)
            received_path, received_headers, received_body = self.requests.get(timeout=5)
            self.assertEqual(received_path, path)
            self.assertEqual(received_body, body)
            self.assertEqual(received_headers["Content-Type"], headers["Content-Type"])
            self.assertEqual(received_headers.get_all("trace-id"), ["synthetic-trace"])
            self.assertEqual(received_headers["Host"], headers["Host"])
            self.assertEqual(received_headers["X-Forwarded-Proto"], "https")

    def test_invalid_paths_and_methods_never_reach_upstream(self):
        for suffix in ["", "/", "/0", "/01", "/-1", "/abc", "/1/", "/1/extra", "-other/1", "/12345678901234567890"]:
            self.assertEqual(self.request("POST", PREFIX + suffix)[0], 404, suffix)
        for method in ["GET", "PUT", "DELETE", "OPTIONS", "HEAD"]:
            self.assertEqual(self.request(method, PREFIX + "/1")[0], 405, method)
        self.assertEqual(self.request("POST", PREFIX + "/1", b"x" * (1024 * 1024 + 1))[0], 413)
        self.assertTrue(self.requests.empty())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--static-only", action="store_true", help="仅静态合同，不能作为真实Nginx通过证据")
    args = parser.parse_args()
    suite = unittest.TestSuite()
    suite.addTests(unittest.defaultTestLoader.loadTestsFromTestCase(TemplateContractTest))
    if not args.static_only:
        suite.addTests(unittest.defaultTestLoader.loadTestsFromTestCase(LiveNginxTest))
    raise SystemExit(0 if unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful() else 1)
