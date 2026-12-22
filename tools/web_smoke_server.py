#!/usr/bin/env python3
"""Shared fake HTTPS server for the browser smoke scripts."""
import ssl
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

CLIENT_WENT_AWAY = (ConnectionError, ssl.SSLEOFError, ssl.SSLZeroReturnError)


class SmokeHandler(BaseHTTPRequestHandler):
    """A handler for a fake server; a client that hung up is normal, other errors are not."""

    def log_message(self, *args):
        pass

    def handle(self):
        try:
            super().handle()
        except CLIENT_WENT_AWAY:
            pass


class SmokeServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.errors = []
        self._errors_lock = threading.Lock()

    def handle_error(self, request, client_address):
        error = sys.exc_info()[1]
        if isinstance(error, CLIENT_WENT_AWAY):
            return
        message = f"{type(error).__name__}: {error}"
        with self._errors_lock:
            self.errors.append(message)
        super().handle_error(request, client_address)

    def check_errors(self, check=None):
        with self._errors_lock:
            errors = list(self.errors)
        if not errors:
            return
        if check is None:
            raise AssertionError("fake server error: " + "; ".join(errors))
        for error in errors:
            check(False, f"fake server error: {error}")


def serve_https(handler, keys: Path, host="127.0.0.1"):
    server = SmokeServer((host, 0), handler)
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-subj", "/CN=127.0.0.1",
                    "-keyout", str(keys / "key.pem"), "-out", str(keys / "cert.pem")], check=True, capture_output=True)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(keys / "cert.pem", keys / "key.pem")
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server
