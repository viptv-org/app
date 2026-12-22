import contextlib
import io
import socket
import ssl
import sys
import threading
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from web_smoke_server import SmokeHandler, SmokeServer


class WebSmokeServerTest(unittest.TestCase):
    def serve(self, handler):
        server = SmokeServer(("127.0.0.1", 0), handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return server

    def request(self, server):
        with socket.create_connection(("127.0.0.1", server.server_port), timeout=2) as client:
            client.sendall(b"GET / HTTP/1.0\r\n\r\n")
            client.recv(1024)

    def test_a_client_that_went_away_is_normal(self):
        for error in (ConnectionResetError, ssl.SSLEOFError, ssl.SSLZeroReturnError):
            with self.subTest(error=error.__name__):
                class Handler(SmokeHandler):
                    def do_GET(self, error=error):
                        raise error("gone")

                server = self.serve(Handler)
                with contextlib.redirect_stderr(io.StringIO()) as stderr:
                    self.request(server)
                self.assertEqual([], server.errors)
                self.assertEqual("", stderr.getvalue())

    def test_a_plain_tls_error_is_reported_as_a_failure(self):
        class Handler(SmokeHandler):
            def do_GET(self):
                raise ssl.SSLError("bad tls")

        server = self.serve(Handler)
        with contextlib.redirect_stderr(io.StringIO()):
            self.request(server)
            for _ in range(100):
                if server.errors:
                    break
                time.sleep(0.01)
        self.assertEqual(["SSLError: ('bad tls',)"], server.errors)
        failures = []
        server.check_errors(lambda ok, message: failures.append((ok, message)))
        self.assertEqual([(False, "fake server error: SSLError: ('bad tls',)")], failures)

    def test_another_server_error_is_reported_as_a_failure(self):
        class Handler(SmokeHandler):
            def do_GET(self):
                raise RuntimeError("boom")

        server = self.serve(Handler)
        with contextlib.redirect_stderr(io.StringIO()):
            self.request(server)
            for _ in range(100):
                if server.errors:
                    break
                time.sleep(0.01)
        self.assertEqual(["RuntimeError: boom"], server.errors)
        failures = []
        server.check_errors(lambda ok, message: failures.append((ok, message)))
        self.assertEqual([(False, "fake server error: RuntimeError: boom")], failures)
        with self.assertRaises(AssertionError):
            server.check_errors()


if __name__ == "__main__":
    unittest.main()
