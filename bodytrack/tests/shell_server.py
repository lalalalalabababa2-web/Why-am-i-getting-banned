# Serves a directory the way studio.handtrack.MainActivity.bundledAsset does:
# "/" is index.html, MIME type by extension, anything else octet-stream.
# usage: python3 shell_server.py <dir> <port>
import http.server, os, sys
ROOT = sys.argv[1]
TYPES = [('.html','text/html'),('.js','text/javascript'),('.css','text/css'),('.wasm','application/wasm'),
         ('.woff2','font/woff2'),('.woff','font/woff'),('.webp','image/webp'),('.png','image/png')]
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        path = self.path.split('?')[0].split('#')[0]
        if path == '/': path = '/index.html'
        f = os.path.join(ROOT, path.lstrip('/'))
        if '..' in path or not os.path.isfile(f):
            self.send_response(404); self.send_header('Content-Type','text/plain'); self.end_headers(); self.wfile.write(b'Not Found'); return
        ctype = next((t for e,t in TYPES if path.endswith(e)), 'application/octet-stream')
        data = open(f,'rb').read()
        self.send_response(200); self.send_header('Content-Type', ctype); self.end_headers(); self.wfile.write(data)
http.server.ThreadingHTTPServer(('127.0.0.1', int(sys.argv[2])), H).serve_forever()
