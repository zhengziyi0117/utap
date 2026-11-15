#!/usr/bin/env python3
"""Local HTTPS fixtures for real eBPF + viewer regression, never injected capture events."""
import argparse,base64,json,ssl
from http.server import BaseHTTPRequestHandler,HTTPServer
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--cert',required=True);p.add_argument('--key',required=True);p.add_argument('--hits',required=True,type=Path);a=p.parse_args()
svg='<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100"><rect width="200" height="100" fill="#2463eb"/><text x="12" y="55" fill="white">SVG response</text></svg>'
fixtures={
 '/json':('application/json','{"ok":true,"items":[{"name":"viewer regression","value":1}]}'.encode()),
 '/xml':('application/xml',b'<root><item id="1">XML response</item></root>'),
 '/html':('text/html',b'<h1>Offline response</h1><p>Captured HTML body</p><img src="https://127.0.0.1:18443/unexpected"><script>fetch("https://127.0.0.1:18443/unexpected")</script>'),
 '/svg':('image/svg+xml',svg.encode()),
 '/image':('image/png',base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aWoAAAAAASUVORK5CYII=')),
 '/form':('application/x-www-form-urlencoded','q=%E4%BD%A0%E5%A5%BD&item=1&item=2&empty='.encode()),
 '/multipart':('multipart/form-data; boundary=abc',b'--abc\r\nContent-Disposition: form-data; name="title"\r\n\r\nMultipart response\r\n--abc--\r\n'),
 '/ndjson':('application/x-ndjson',b'{"event":1}\n{"event":2}\n'),
 '/events':('text/event-stream',b'event: update\ndata: {"ok":true}\n\ndata: [DONE]\n\n'),
 '/charset':('text/plain; charset=GB18030','中文编码预览'.encode('GB18030')),
}
hits={}
class Handler(BaseHTTPRequestHandler):
 def do_GET(self):
  hits[self.path]=hits.get(self.path,0)+1;a.hits.write_text(json.dumps(hits))
  mime,data=fixtures.get(self.path,('text/plain',b'unexpected network request'))
  self.send_response(200);self.send_header('Content-Type',mime);self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
 def log_message(self,*args):pass
server=HTTPServer(('127.0.0.1',18443),Handler)
ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.load_cert_chain(a.cert,a.key);server.socket=ctx.wrap_socket(server.socket,server_side=True)
print('Local TLS regression server ready',flush=True)
server.serve_forever()
