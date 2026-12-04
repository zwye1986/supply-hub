"""湖南通知模板及隔离 Nginx 验证；不连接共享站点。"""
import unittest
import test_renyue_callback_nginx as fixture

ROOT = "/callbacks/suppliers/hn-csw"


class TemplateContractTest(unittest.TestCase):
    def test_numeric_version_and_body_limit(self):
        text = fixture.TEMPLATE.read_text()
        block = text.split('location ~ "^' + ROOT + '/[1-9][0-9]{0,18}$" {', 1)
        self.assertEqual(len(block), 2)
        self.assertIn('client_max_body_size 16k;', block[1].split('\n    }', 1)[0])


class LiveNginxTest(fixture.LiveNginxTest):
    def test_post_preserves_path_body_headers_and_ack(self):
        path = ROOT + '/42'
        body = b'{"extension":"synthetic +/%", "state":1}'
        for reply in [(200, 'application/json', b'{"code":0}'), (409, 'application/json', b'{"code":1}')]:
            type(self).reply = reply
            self.assertEqual(self.request('POST', path, body, {'Content-Type': 'application/json'}), reply)
            received_path, headers, received = self.requests.get(timeout=5)
            self.assertEqual((received_path, headers['Content-Type'], received), (path, 'application/json', body))

    def test_invalid_paths_and_methods_never_reach_upstream(self):
        for suffix in ['', '/0', '/01', '/abc', '/1/extra', '-other/1']:
            self.assertEqual(self.request('POST', ROOT + suffix)[0], 404)
        self.assertEqual(self.request('GET', ROOT + '/42')[0], 405)
        self.assertEqual(self.request('POST', ROOT + '/42', b'x' * 16385)[0], 413)
        self.assertTrue(self.requests.empty())
