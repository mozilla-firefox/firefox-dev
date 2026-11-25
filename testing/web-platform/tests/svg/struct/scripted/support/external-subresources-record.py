import base64
import json

STASH_PATH = "/svg/struct/scripted/external-subresources"

PNG = base64.b64decode(
    b"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
)

BODIES = {
    b"css": (b"text/css", b""),
    b"png": (b"image/png", PNG),
    b"font": (b"font/woff2", b""),
    b"svg": (
        b"image/svg+xml",
        b'<svg xmlns="http://www.w3.org/2000/svg"><rect id="x" width="1" height="1"/></svg>',
    ),
    b"js": (b"text/javascript", b""),
    b"html": (b"text/html", b"<!doctype html>"),
}


SVG_NS = 'xmlns="http://www.w3.org/2000/svg" xmlns:xhtml="http://www.w3.org/1999/xhtml"'

CASES = {
    "style-import": '<style>@import url("{rec}css");</style>',
    "xml-stylesheet-pi": None,
    "font-face": '<style>@font-face {{ font-family: f; src: url("{rec}font"); }} text {{ font-family: f; }}</style>'
    '<text x="0" y="20">text</text>',
    "image": '<image href="{rec}png" width="10" height="10"/>',
    "feImage": '<filter id="f"><feImage href="{rec}png"/></filter><rect width="10" height="10" filter="url(#f)"/>',
    "css-mask-image": '<style>.m {{ mask-image: url("{rec}png"); }}</style><rect class="m" width="10" height="10"/>',
    "nested-external-use": '<use href="{rec}svg#x"/>',
    "external-paint-server": '<rect width="10" height="10" fill="url({rec}svg#x)"/>',
    "script": '<script href="{rec}js"/>',
    "foreignObject-img": '<foreignObject width="10" height="10"><xhtml:img src="{rec}png"/></foreignObject>',
    "foreignObject-link-stylesheet": '<foreignObject width="10" height="10"><xhtml:link rel="stylesheet" href="{rec}css"/></foreignObject>',
    "foreignObject-background-image": '<foreignObject width="10" height="10">'
    '<xhtml:div style="width: 10px; height: 10px; background-image: url({rec}png)"/></foreignObject>',
    "foreignObject-iframe": '<foreignObject width="10" height="10"><xhtml:iframe src="{rec}html"/></foreignObject>',
    "image-inside-referenced-element": None,
    "image-inside-referenced-element-absolute-url": None,
}


def external_document(key, case):
    rec = "external-subresources-record.py?key=%s&amp;type=" % key
    prolog = '<?xml version="1.0"?>\n'
    target = '<rect id="target" width="10" height="10"/>'
    body = ""
    if case == "xml-stylesheet-pi":
        prolog += '<?xml-stylesheet type="text/css" href="%scss"?>\n' % rec
    elif case == "image-inside-referenced-element":
        target = '<g id="target"><image href="%spng" width="10" height="10"/></g>' % rec
    elif case == "image-inside-referenced-element-absolute-url":
        target = '<g id="target"><image href="/svg/struct/scripted/support/%spng" width="10" height="10"/></g>' % rec
    else:
        body = CASES[case].format(rec=rec)
    return "%s<svg %s>%s%s</svg>" % (prolog, SVG_NS, target, body)


def record(request, key, entry):
    with request.server.stash.lock:
        hits = request.server.stash.take(key, STASH_PATH) or []
        hits.append(entry)
        request.server.stash.put(key, hits, STASH_PATH)


def main(request, response):
    key = request.GET.first(b"key")

    if b"take" in request.GET:
        with request.server.stash.lock:
            hits = request.server.stash.take(key, STASH_PATH) or []
            request.server.stash.put(key, hits, STASH_PATH)
        response.headers.set(b"Content-Type", b"application/json")
        response.headers.set(b"Cache-Control", b"no-store")
        return json.dumps(hits)

    kind = request.GET.first(b"type")
    record(request, key, kind.decode())
    if kind == b"doc":
        case = request.GET.first(b"case").decode()
        response.headers.set(b"Content-Type", b"image/svg+xml")
        response.headers.set(b"Cache-Control", b"no-store")
        return external_document(key.decode(), case)
    content_type, body = BODIES[kind]
    response.headers.set(b"Content-Type", content_type)
    response.headers.set(b"Cache-Control", b"no-store")
    response.headers.set(b"Access-Control-Allow-Origin", b"*")
    return body
