# -*- coding: utf-8 -*-
"""极简轮询反向代理：8090 -> 8081/8082 交替转发（模拟网关负载均衡）。"""
import http.client, socketserver, threading
from http.server import BaseHTTPRequestHandler

BACKENDS = [("127.0.0.1", 8081), ("127.0.0.1", 8082)]
_rr = [0]
_rr_lock = threading.Lock()

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _forward(self):
        with _rr_lock:
            i = _rr[0]; _rr[0] = (i + 1) % len(BACKENDS)
        bh, bp = BACKENDS[i]
        try:
            c = http.client.HTTPConnection(bh, bp, timeout=15)
            body = None
            if self.headers.get("Content-Length"):
                body = self.rfile.read(int(self.headers["Content-Length"]))
            c.request(self.command, self.path, body=body,
                      headers={k: v for k, v in self.headers.items()
                               if k.lower() not in ("host", "connection")})
            r = c.getresponse()
            data = r.read()
            self.send_response(r.status)
            for k, v in r.getheaders():
                if k.lower() not in ("transfer-encoding", "connection"):
                    self.send_header(k, v)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            c.close()
        except Exception as e:
            self.send_error(502, str(e))

    do_GET = do_POST = do_PUT = do_DELETE = _forward

    def log_message(self, *a):
        pass

class Server(socketserver.ThreadingMixIn, socketserver.TCPServer):
    daemon_threads = True
    allow_reuse_address = True

if __name__ == "__main__":
    print("round-robin proxy 0.0.0.0:8090 -> 8081/8082")
    Server(("0.0.0.0", 8090), Handler).serve_forever()
