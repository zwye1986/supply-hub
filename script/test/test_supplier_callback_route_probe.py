"""只连接本地 TLS 夹具；证书由 OpenSSL 临时生成，不使用真实凭据。"""

import http.server
import json
import os
from pathlib import Path
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest


SCRIPT = Path(__file__).with_name("supplier_callback_route_probe.py")
ROUTE = "/internal/supplier-callback-routes/resolve"
HEADER = "X-Supplier-Callback-Route-Token"
CASE = {"caseId": 1, "supplier": "SZ_CARD", "merchantOrderNo": "0007-CaseSensitive",
        "supplierOrderNo": "供应Fixture-0004"}
TOKENS = {f"{target}_{supplier}_ROUTE_TOKEN": f"synthetic-only-test-{target}-{supplier}"
          for target in ("CARD_SHOP", "SUPPLY_HUB") for supplier in ("SZ_CARD", "RENYUE")}
MISS = b'{"decision":"NOT_FOUND"}'
CARD_MATCH = b'{"decision":"MATCHED"}'
HUB_MATCH = b'{"decision":"MATCHED","connectorVersionId":"12"}'


def run_cli(argv, cases, env):
    return subprocess.run([sys.executable, str(SCRIPT), *argv], input=json.dumps(cases),
                          env=env, capture_output=True, text=True, timeout=10)


class InputTest(unittest.TestCase):
    def test_invalid_second_url_is_rejected_before_probing(self):
        host = "https://localhost:1"
        for url in ("http://localhost" + ROUTE, host + ROUTE + "?", host + ROUTE + "#",
                    host + ROUTE + "/", host + ROUTE.replace("resolve", "%72esolve"),
                    "https://sensitive-url-user@localhost" + ROUTE,
                    "https://localhost\\other" + ROUTE, host + "\n" + ROUTE,
                    "https:///" + ROUTE, "https://localhost:0" + ROUTE,
                    "https://localhost:" + ROUTE, "https://localhost:99999" + ROUTE,
                    "https://.." + ROUTE, "https://[127.0.0.1]" + ROUTE):
            with self.subTest(url=url):
                result = run_cli(["--card-shop-url", host + ROUTE, "--supply-hub-url", url],
                                 [CASE], {**os.environ, **TOKENS})
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (2, "", "ENDPOINT_CONFIG_ERROR\n"))

    def test_invalid_case_batch_and_bad_credentials_are_sanitized(self):
        argv = ["--card-shop-url", "https://localhost:1" + ROUTE,
                "--supply-hub-url", "https://localhost:2" + ROUTE]
        for bad_case in ({**CASE, "caseId": True}, {**CASE, "caseId": "sensitive-id"},
                         {**CASE, "caseId": 2, "merchantOrderNo": 7}, {**CASE, "caseId": 2, "merchantOrderNo": "1" * 65},
                         {**CASE, "caseId": 2, "merchantOrderNo": " 0007"},
                         {**CASE, "caseId": 2, "supplierOrderNo": None}, {**CASE, "caseId": 2, "supplier": "wrong"},
                         CASE):  # 重复编号也须在请求前识别。
            with self.subTest(bad_case=bad_case):
                result = run_cli(argv, [CASE, bad_case], {**os.environ, **TOKENS})
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (2, "", "CASE_INPUT_ERROR\n"))
        for value in ("", "secret\nheader-injection", TOKENS["CARD_SHOP_SZ_CARD_ROUTE_TOKEN"]):
            with self.subTest(value=value):
                result = run_cli(argv, [CASE], {**os.environ, **TOKENS,
                                               "SUPPLY_HUB_SZ_CARD_ROUTE_TOKEN": value})
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (2, "", "TOKEN_CONFIG_ERROR\n"))

    def test_argument_errors_do_not_echo_values(self):
        result = run_cli(["--unexpected=secret"], [CASE], os.environ)
        self.assertEqual((result.returncode, result.stdout, result.stderr), (2, "", "CLI_USAGE_ERROR\n"))


@unittest.skipUnless(shutil.which("openssl"), "本地 TLS 夹具需要 openssl 生成临时证书")
class LiveTlsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory(prefix="supplier-route-probe-")
        cls.addClassCleanup(directory.cleanup)
        cert = str(Path(directory.name) / "cert.pem")
        key = str(Path(directory.name) / "key.pem")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                        "-keyout", key, "-out", cert],
                       check=True, capture_output=True, timeout=20)
        cls.env = {**os.environ, **TOKENS, "SSL_CERT_FILE": cert}
        cls.env.pop("SSLKEYLOGFILE", None)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        cls.servers = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
                self.server.requests.append((self.command, self.path, self.headers.get(HEADER),
                                             json.loads(body) if body else None))
                status, payload, headers, delay = self.server.reply
                time.sleep(delay)
                self.send_response(status)
                if "Content-Type" not in headers:
                    self.send_header("Content-Type", "application/json")
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                try:
                    self.wfile.write(payload)
                except (BrokenPipeError, ConnectionResetError, ssl.SSLEOFError):
                    pass

            def do_GET(self):
                self.do_POST()

            def log_message(self, *_args):
                pass

        for _ in range(2):
            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
            cls.addClassCleanup(server.server_close)
            server.socket = context.wrap_socket(server.socket, server_side=True)
            thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
            thread.start()
            cls.addClassCleanup(thread.join)
            cls.addClassCleanup(server.shutdown)
            cls.servers.append(server)

    def setUp(self):
        self.card, self.hub = self.servers
        for server in self.servers:
            server.requests = []
            server.reply = (200, MISS, {}, 0)
        self.argv = ["--card-shop-url", f"https://localhost:{self.card.server_port}{ROUTE}",
                     "--supply-hub-url", f"https://localhost:{self.hub.server_port}{ROUTE}"]

    def report(self, *, cases=None, env=None, extra=()):
        result = run_cli([*self.argv, *extra], [CASE] if cases is None else cases, env or self.env)
        self.assertEqual((result.returncode, result.stderr), (0, ""))
        for secret in (CASE["merchantOrderNo"], CASE["supplierOrderNo"], *TOKENS.values(),
                       "sensitive-response-marker", "https://"):
            self.assertNotIn(secret, result.stdout)
        reports = [json.loads(line) for line in result.stdout.splitlines()]
        for report in reports:
            self.assertEqual(set(report), {"caseId", "outcome", "cardShop", "supplyHub"})
            for side in ("cardShop", "supplyHub"):
                self.assertGreaterEqual(report[side]["elapsedMs"], 0)
        return reports

    def test_exact_tls_post_and_independent_supplier_and_target_tokens(self):
        self.hub.reply = (200, HUB_MATCH, {}, 0)
        other = {"caseId": 2, "supplier": "RENYUE", "merchantOrderNo": "00Ab"}
        with tempfile.TemporaryDirectory() as directory:
            case_file = Path(directory) / "cases.json"
            case_file.write_text(json.dumps([CASE, other]), encoding="utf-8")
            reports = self.report(cases=None, extra=(str(case_file),))
        self.assertEqual([report["caseId"] for report in reports], [1, 2])
        for report in reports:
            self.assertEqual(report["outcome"], "SUPPLY_HUB_CANDIDATE")
            self.assertEqual(report["supplyHub"]["connectorVersionId"], "12")
        for server, target in ((self.card, "CARD_SHOP"), (self.hub, "SUPPLY_HUB")):
            expected = [("POST", ROUTE, TOKENS[f"{target}_{case['supplier']}_ROUTE_TOKEN"],
                         {key: value for key, value in case.items() if key != "caseId"})
                        for case in (CASE, other)]
            self.assertEqual(server.requests, expected)

    def test_only_complementary_decisions_yield_a_candidate(self):
        for card, hub, result in ((MISS, MISS, "NO_ROUTE"), (CARD_MATCH, HUB_MATCH, "NO_ROUTE"),
                                  (CARD_MATCH, MISS, "CARD_SHOP_CANDIDATE"),
                                  (MISS, HUB_MATCH, "SUPPLY_HUB_CANDIDATE")):
            with self.subTest(result=result, card=card):
                self.card.reply = (200, card, {}, 0)
                self.hub.reply = (200, hub, {}, 0)
                self.assertEqual(self.report()[0]["outcome"], result)

    def test_non_200_status_never_counts_as_explicit_not_found(self):
        self.card.reply = (200, CARD_MATCH, {}, 0)
        for status, category in ((401, "AUTH_ERROR"), (403, "AUTH_ERROR"), (404, "HTTP_NOT_FOUND"),
                                 (409, "HTTP_CONFLICT"), (201, "UNEXPECTED_HTTP_STATUS"),
                                 (500, "UNEXPECTED_HTTP_STATUS")):
            with self.subTest(status=status):
                self.hub.reply = (status, MISS, {}, 0)
                report = self.report()[0]
                self.assertEqual((report["outcome"], report["supplyHub"]["category"]),
                                 ("NO_ROUTE", category))

    def test_200_requires_exact_json_shape_and_positive_decimal_version(self):
        self.card.reply = (200, MISS, {}, 0)
        invalid = [CARD_MATCH, b'{"decision":"MATCHED","connectorVersionId":12}',
                   b'{"decision":"MATCHED","connectorVersionId":"0"}',
                   b'{"decision":"MATCHED","connectorVersionId":"-12"}',
                   b'{"decision":"MATCHED","connectorVersionId":"12\\n"}',
                   '{"decision":"MATCHED","connectorVersionId":"１２"}'.encode(),
                   b'{"decision":"NOT_FOUND","connectorVersionId":null}',
                   b'{"decision":"MATCHED","decision":"NOT_FOUND","connectorVersionId":"12"}',
                   b'{"decision":"MATCHED","connectorVersionId":"12","leak":"sensitive-response-marker"}',
                   b'{"decision":[]}', b'{"decision":"UNKNOWN"}', b'[null]', HUB_MATCH + b'{}',
                   b'{', b'\xff', HUB_MATCH + b' ' * 4096]
        for body in invalid:
            with self.subTest(body=body[:120]):
                self.hub.reply = (200, body, {}, 0)
                report = self.report()[0]
                self.assertEqual((report["outcome"], report["supplyHub"]["category"]),
                                 ("NO_ROUTE", "INVALID_RESPONSE"))
        self.card.reply = (200, HUB_MATCH, {}, 0)
        self.hub.reply = (200, MISS, {}, 0)
        self.assertEqual(self.report()[0]["cardShop"]["category"], "INVALID_RESPONSE")

    def test_non_json_content_type_and_truncated_200_are_not_decisions(self):
        self.card.reply = (200, CARD_MATCH, {}, 0)
        for headers in ({"Content-Type": "text/plain"}, {"Content-Length": str(len(MISS) + 1)}):
            with self.subTest(headers=headers):
                self.hub.reply = (200, MISS, headers, 0)
                report = self.report()[0]
                self.assertEqual((report["outcome"], report["supplyHub"]["category"]),
                                 ("NO_ROUTE", "INVALID_RESPONSE"))

    def test_redirect_is_not_followed_even_to_the_other_resolver(self):
        for status in (301, 302, 303, 307, 308):
            with self.subTest(status=status):
                self.hub.requests.clear()
                self.card.reply = (status, MISS, {"Location": self.argv[-1]}, 0)
                self.hub.reply = (200, HUB_MATCH, {}, 0)
                report = self.report()[0]
                self.assertEqual((report["outcome"], report["cardShop"]["category"]),
                                 ("NO_ROUTE", "REDIRECT"))
                self.assertEqual(len(self.hub.requests), 1)
                self.assertEqual(self.hub.requests[0][2], TOKENS["SUPPLY_HUB_SZ_CARD_ROUTE_TOKEN"])

    def test_certificate_trust_and_hostname_are_required(self):
        env = dict(self.env)
        del env["SSL_CERT_FILE"]
        report = self.report(env=env)[0]
        self.assertEqual((report["outcome"], report["cardShop"]["category"]), ("NO_ROUTE", "TLS_ERROR"))
        self.argv[1] = self.argv[1].replace("localhost", "127.0.0.1")
        self.hub.reply = (200, HUB_MATCH, {}, 0)
        report = self.report()[0]
        self.assertEqual((report["outcome"], report["cardShop"]["category"]), ("NO_ROUTE", "TLS_ERROR"))
        self.assertEqual(self.card.requests, [])

    def test_invalid_ca_bundle_fails_without_echoing_path(self):
        env = {**self.env, "SSL_CERT_FILE": "/nonexistent/sensitive-ca-path"}
        result = run_cli(self.argv, [CASE], env)
        self.assertEqual((result.returncode, result.stdout, result.stderr), (2, "", "TLS_CONFIG_ERROR\n"))
        self.assertEqual([server.requests for server in self.servers], [[], []])

    def test_inherited_proxy_and_tls_key_logging_are_not_used(self):
        self.hub.reply = (200, HUB_MATCH, {}, 0)
        with tempfile.TemporaryDirectory() as directory:
            keylog = Path(directory) / "keylog"
            proxy = "http://127.0.0.1:1"
            env = {**self.env, "SSLKEYLOGFILE": str(keylog), "HTTPS_PROXY": proxy, "https_proxy": proxy,
                   "NO_PROXY": "", "no_proxy": ""}
            self.assertEqual(self.report(env=env)[0]["outcome"], "SUPPLY_HUB_CANDIDATE")
            self.assertFalse(keylog.exists())

    def test_timeout_is_not_used_as_not_found(self):
        self.card.reply = (200, MISS, {}, 0.5)
        self.hub.reply = (200, HUB_MATCH, {}, 0)
        report = self.report(extra=("--timeout-seconds", "0.2"))[0]
        self.assertEqual((report["outcome"], report["cardShop"]["category"]), ("NO_ROUTE", "TIMEOUT"))


if __name__ == "__main__":
    unittest.main()
