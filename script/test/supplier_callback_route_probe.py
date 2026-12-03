#!/usr/bin/env python3
"""只查询归属，输出逐行 JSON，不接收、转发回调或返回回调地址。

设计：docs/superpowers/plans/2026-12-03-supplier-callback-route-resolution.md#2-只判归属不接供应商回调流量
"""

import argparse
import http.client
from http import HTTPStatus
import ipaddress
import json
import os
import re
import socket
import ssl
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, HTTPSHandler, ProxyHandler, Request, build_opener


RESOLVE_PATH = "/internal/supplier-callback-routes/resolve"
TOKEN_HEADER = "X-Supplier-Callback-Route-Token"
TARGETS = ("CARD_SHOP", "SUPPLY_HUB")
SUPPLIERS = {"SZ_CARD", "RENYUE"}
MATCHED = "MATCHED"
NOT_FOUND = "NOT_FOUND"
VERSION_FIELD = "connectorVersionId"
MERCHANT_ORDER_MAX_CHARS = 64
SUPPLIER_ORDER_MAX_CHARS = 128
MAX_SAFE_CASE_ID = (1 << 53) - 1  # JSON 常见消费者可无损读取的整数上界。
MAX_RESPONSE_BYTES = 1024  # 响应仅有判定和可选的版本号。
MIN_TOKEN_LENGTH = 32
MAX_TOKEN_LENGTH = 512
DEFAULT_TIMEOUT_SECONDS = 5
MAX_TIMEOUT_SECONDS = 60
HTTPS_DEFAULT_PORT = 443
JSON_MEDIA_TYPE = "application/json"


class SafeArgumentParser(argparse.ArgumentParser):
    """参数错误不能回显命令行传入的数据。"""

    def error(self, _message):
        self.exit(2, "CLI_USAGE_ERROR\n")


class NoRedirects(HTTPRedirectHandler):
    """直接交给 urllib 的默认 HTTP 错误处理，不读取 Location。"""

    def http_error_302(self, *_args):
        return None

    http_error_301 = http_error_303 = http_error_307 = http_error_308 = http_error_302


def endpoint_identity(url):
    """验证 HTTPS 查询端点，拒绝可能被 URL 解析器归一化的输入。"""
    if not re.fullmatch(r"https://(?:[A-Za-z0-9.-]+|\[[0-9A-Fa-f:.]+\])(?::[0-9]{1,5})?"
                        + RESOLVE_PATH, url):
        raise ValueError
    parsed = urlsplit(url)
    if parsed.port == 0:
        raise ValueError
    if parsed.netloc.startswith("["):
        host = str(ipaddress.IPv6Address(parsed.hostname))
    else:
        host = parsed.hostname.removesuffix(".")
        if not all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label)
                   for label in host.split(".")):
            raise ValueError
    return host, parsed.port or HTTPS_DEFAULT_PORT


def unique_object(pairs):
    """重复 JSON 字段不能由解析器悄悄覆盖。"""
    value = {}
    for key, item in pairs:
        if key in value:
            raise ValueError
        value[key] = item
    return value


def read_cases(path):
    """先校验整个批次，保留单号原字符；caseId 不进入请求。"""
    if path == "-":
        data = sys.stdin.buffer.read()
    else:
        with open(path, "rb") as stream:
            data = stream.read()
    cases = json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
    if not isinstance(cases, list) or not cases:
        raise ValueError
    ids = set()
    requests = []
    for case in cases:
        required_fields = {"caseId", "supplier", "merchantOrderNo"}
        if not isinstance(case, dict) or set(case) not in (required_fields,
                                                           required_fields | {"supplierOrderNo"}):
            raise ValueError
        case_id, supplier = case.pop("caseId"), case["supplier"]
        if type(case_id) is not int or not 1 <= case_id <= MAX_SAFE_CASE_ID or case_id in ids:
            raise ValueError
        if not isinstance(supplier, str) or supplier not in SUPPLIERS:
            raise ValueError
        for field, max_chars in (("merchantOrderNo", MERCHANT_ORDER_MAX_CHARS),
                                 ("supplierOrderNo", SUPPLIER_ORDER_MAX_CHARS)):
            if field in case:
                order_no = case[field]
                if (not isinstance(order_no, str) or not order_no or order_no != order_no.strip()
                        or len(order_no) > max_chars):
                    raise ValueError
        ids.add(case_id)
        requests.append((case_id, supplier, json.dumps(case, ensure_ascii=False).encode("utf-8")))
    return requests


def status_category(status):
    if status in (HTTPStatus.UNAUTHORIZED, HTTPStatus.FORBIDDEN):
        return "AUTH_ERROR"
    if status == HTTPStatus.NOT_FOUND:
        return "HTTP_NOT_FOUND"
    if status == HTTPStatus.CONFLICT:
        return "HTTP_CONFLICT"
    if 300 <= status < 400:
        return "REDIRECT"
    return "UNEXPECTED_HTTP_STATUS"


def probe(opener, url, token, body, timeout_seconds, *, supply_hub):
    """仅解析严格 200 响应。失败只返回固定类别，不包含异常文本或远端报文。"""
    start = time.monotonic()
    request = Request(url, data=body, method="POST",
                      headers={"Content-Type": JSON_MEDIA_TYPE, "Accept": JSON_MEDIA_TYPE,
                               TOKEN_HEADER: token})
    try:
        with opener.open(request, timeout=timeout_seconds) as response:
            if response.status != HTTPStatus.OK:
                result = {"category": status_category(response.status)}
            else:
                if response.headers.get_content_type() != JSON_MEDIA_TYPE:
                    raise ValueError
                payload = response.read(MAX_RESPONSE_BYTES + 1)
                length = response.getheader("Content-Length")
                if len(payload) > MAX_RESPONSE_BYTES or (length is not None and
                        (not re.fullmatch(r"[0-9]+", length) or len(payload) != int(length))):
                    raise ValueError
                data = json.loads(payload.decode("utf-8"), object_pairs_hook=unique_object)
                if not isinstance(data, dict):
                    raise ValueError
                decision = data.get("decision")
                if decision == MATCHED and supply_hub:
                    version = data.get(VERSION_FIELD)
                    if (set(data) != {"decision", VERSION_FIELD} or not isinstance(version, str)
                            or not re.fullmatch(r"[1-9][0-9]*", version)):
                        raise ValueError
                    result = {"decision": MATCHED, VERSION_FIELD: version}
                elif set(data) == {"decision"} and decision in (MATCHED, NOT_FOUND):
                    result = {"decision": decision}
                else:
                    raise ValueError
    except HTTPError as error:
        error.close()
        result = {"category": status_category(error.code)}
    except (ValueError, RecursionError, http.client.HTTPException):
        result = {"category": "INVALID_RESPONSE"}
    except OSError as error:
        cause = error.reason if isinstance(error, URLError) else error
        if isinstance(cause, socket.timeout):
            result = {"category": "TIMEOUT"}
        elif isinstance(cause, ssl.SSLError):
            result = {"category": "TLS_ERROR"}
        else:
            result = {"category": "TRANSPORT_ERROR"}
    result["elapsedMs"] = round((time.monotonic() - start) * 1000)
    return result


def main():
    parser = SafeArgumentParser(prog="supplier_callback_route_probe.py", allow_abbrev=False,
                                description="只读归属诊断（不转发）；每个案例输出一行 JSON。")
    parser.add_argument("--card-shop-url", required=True, help="卡管 HTTPS 完整 resolve 地址")
    parser.add_argument("--supply-hub-url", required=True, help="中台 HTTPS 完整 resolve 地址")
    parser.add_argument("--timeout-seconds", type=float, default=DEFAULT_TIMEOUT_SECONDS,
                        help="每侧 Socket 超时秒数（默认 5，最大 60）")
    parser.add_argument("cases", nargs="?", default="-", help="UTF-8 JSON 案例数组文件；- 从标准输入读取")
    args = parser.parse_args()
    if not 0 < args.timeout_seconds <= MAX_TIMEOUT_SECONDS:
        parser.error("invalid timeout")

    try:
        if endpoint_identity(args.card_shop_url) == endpoint_identity(args.supply_hub_url):
            raise ValueError
    except ValueError:
        print("ENDPOINT_CONFIG_ERROR", file=sys.stderr)
        return 2
    try:
        cases = read_cases(args.cases)
    except (OSError, ValueError, RecursionError):
        print("CASE_INPUT_ERROR", file=sys.stderr)
        return 2
    needed_suppliers = {supplier for _, supplier, _ in cases}
    tokens = {(target, supplier): os.environ.get(f"{target}_{supplier}_ROUTE_TOKEN", "")
              for target in TARGETS for supplier in needed_suppliers}
    if (any(not MIN_TOKEN_LENGTH <= len(token) <= MAX_TOKEN_LENGTH or not re.fullmatch(r"[!-~]+", token)
            for token in tokens.values())
            or len(set(tokens.values())) != len(tokens)):
        print("TOKEN_CONFIG_ERROR", file=sys.stderr)
        return 2

    # 必须校验证书和主机名；不采用 SSLKEYLOGFILE 或环境代理设置。
    try:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ca_file = os.environ.get("SSL_CERT_FILE")
        if ca_file is None:
            context.load_default_certs(ssl.Purpose.SERVER_AUTH)
        else:
            # 某些 LibreSSL 版本的默认加载不会采用此环境变量中的 CA 文件。
            context.load_verify_locations(cafile=ca_file)
    except OSError:
        print("TLS_CONFIG_ERROR", file=sys.stderr)
        return 2
    opener = build_opener(ProxyHandler({}), NoRedirects(), HTTPSHandler(context=context))
    for case_id, supplier, body in cases:
        card = probe(opener, args.card_shop_url, tokens["CARD_SHOP", supplier], body,
                     args.timeout_seconds, supply_hub=False)
        hub = probe(opener, args.supply_hub_url, tokens["SUPPLY_HUB", supplier], body,
                    args.timeout_seconds, supply_hub=True)
        decisions = card.get("decision"), hub.get("decision")
        outcome = {(MATCHED, NOT_FOUND): "CARD_SHOP_CANDIDATE",
                   (NOT_FOUND, MATCHED): "SUPPLY_HUB_CANDIDATE"}.get(decisions, "NO_ROUTE")
        print(json.dumps({"caseId": case_id, "outcome": outcome, "cardShop": card, "supplyHub": hub}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
