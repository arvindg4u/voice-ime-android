#!/usr/bin/env python3
"""Serve docs/ so the design concept pages can be viewed in a browser.

`make docs-preview` wrappers this. Three things it does that a bare
`python3 -m http.server` does not:

1. `GET /` redirects to the app-surface concept page. docs/ has no index.html,
   so a bare server lands the reader on a directory listing, which is not what
   anyone meant to look at.
2. Responses are `no-store`. These pages are edited and re-read in the same
   minute; a cached copy silently shows the previous design.
3. Binds 0.0.0.0 and prints the URL, because the sandbox preview proxy reaches
   the process from outside the container.

Usage:  python3 tools/serve_docs.py [port]     (default 4173)
"""

import functools
import os
import sys
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

DOCS = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "docs")
LANDING = "/design/app-surface.html"


class Handler(SimpleHTTPRequestHandler):
    def do_GET(self):  # noqa: N802 - stdlib naming
        if self.path in ("/", "/index.html"):
            self.send_response(302)
            self.send_header("Location", LANDING)
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            return
        super().do_GET()

    def end_headers(self):
        # `_headers_buffer` is a list of byte strings, not a blob: scan the lines.
        # Stamping no-store here covers both the redirect and every static file
        # without repeating it per call site. Done before super(), because
        # super() flushes the buffer.
        already = any(
            b"Cache-Control" in line
            for line in getattr(self, "_headers_buffer", [])
        )
        if not already:
            self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 4173
    handler = functools.partial(Handler, directory=DOCS)
    httpd = ThreadingHTTPServer(("0.0.0.0", port), handler)
    print(f"serving {DOCS} on http://0.0.0.0:{port}/ -> {LANDING}", flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
