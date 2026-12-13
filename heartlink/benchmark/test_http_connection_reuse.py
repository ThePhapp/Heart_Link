"""Verify the load client reuses sockets and exposes failures without retry."""

import importlib.util
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import threading
import types
import unittest
from unittest.mock import patch


class ConnectionReuseTests(unittest.TestCase):
    def test_reuse_and_disconnection_without_retry(self):
        clients = []

        class Handler(BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'

            def do_GET(self):
                clients.append(self.client_address)
                if self.path == '/disconnect':
                    self.close_connection = True
                    return
                self.send_response(200)
                self.send_header('Content-Length', '2')
                self.end_headers()
                self.wfile.write(b'{}')

            def log_message(self, *args):
                pass

        spec = importlib.util.spec_from_file_location('transport_fixture', Path(__file__).with_name('paired_final_benchmark.py'))
        module = importlib.util.module_from_spec(spec)
        with patch.dict('sys.modules', {'psutil': types.ModuleType('psutil')}):
            spec.loader.exec_module(module)
        bench = module.Benchmark.__new__(module.Benchmark)
        bench.args = types.SimpleNamespace(keep_alive=True)
        bench.tokens, bench.connections, bench.rows = {1: 'test-only'}, {}, []
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            port = server.server_port
            self.assertEqual(200, bench.request(port, '/first')[0])
            self.assertEqual(200, bench.request(port, '/second')[0])
            self.assertEqual(clients[0], clients[1])
            self.assertEqual(0, bench.request(port, '/disconnect', record={'case': 'failure'})[0])
            self.assertEqual(3, len(clients))
            self.assertEqual({}, bench.connections)
            self.assertEqual('RemoteDisconnected', bench.rows[0]['error'])
            self.assertIsNotNone(bench.rows[0]['error_detail'])
        finally:
            for connection in bench.connections.values():
                connection.close()
            server.shutdown()
            server.server_close()
            worker.join(timeout=5)


if __name__ == '__main__':
    unittest.main()
