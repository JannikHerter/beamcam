#!/usr/bin/env python3
"""Builds the Beamcam website from site/src into site/dist.

    python3 site/build.py                 build
    python3 site/build.py --serve         build, then show it on http://localhost:8000
    python3 site/build.py --strict        build, and fail while the contact details are missing
    python3 site/build.py --version 0.3.0 link the downloads of that release (default: the
                                          version in apps/linux/pyproject.toml)

Needs Python 3.11 or newer and nothing else.

How it works: every page is a file in src/pages. Its first lines say where the page goes
("path": a folder like help/, or a file like 404.html), its title and its description; the rest is the page's HTML. A page is either
written once per language (help.en.html, help.de.html) or once for all languages
(home.html) with its words taken from src/strings.toml. Inside a page, {{name}} is replaced
with a value and {{> name}} with the file src/parts/name.html (or name.en.html, name.de.html).
"""

import functools
import http.server
import re
import shutil
import sys
import tomllib
from pathlib import Path

SITE = Path(__file__).resolve().parent
SRC = SITE / "src"
OUT = SITE / "dist"
REPO = SITE.parent
LANGS = ("en", "de")
PLACEHOLDER = re.compile(r"\{\{(>?)\s*([\w.-]+)\s*\}\}")


def fail(message):
    sys.exit(f"build.py: {message}")


def read(path):
    return path.read_text(encoding="utf-8")


def for_language(folder, name, lang):
    """The file for one language, or the one shared by all languages."""
    for candidate in (folder / f"{name}.{lang}.html", folder / f"{name}.html"):
        if candidate.exists():
            return candidate
    fail(f"{folder.name}/{name} is missing for language '{lang}'")


def render(text, values, lang, where):
    def replace(match):
        include, name = match.groups()
        if include:
            part = for_language(SRC / "parts", name, lang)
            return render(read(part), values, lang, part.name)
        if name not in values:
            fail(f"{where} uses {{{{{name}}}}}, which does not exist for language '{lang}'")
        return render(str(values[name]), values, lang, where)

    return PLACEHOLDER.sub(replace, text)


def split_page(path):
    """A page file is "key: value" lines, a line with ---, then the HTML."""
    head, separator, body = read(path).partition("\n---\n")
    if not separator:
        fail(f"{path.name} needs a line with --- after its title and path")
    meta = {}
    for line in head.strip().splitlines():
        key, colon, value = line.partition(":")
        if not colon:
            fail(f"{path.name}: expected 'key: value', got '{line}'")
        meta[key.strip()] = value.strip()
    for key in ("path", "title", "description"):
        if key not in meta:
            fail(f"{path.name} has no '{key}:' line")
    return meta, body


def relative(from_path, to_path):
    """Link from one page to another that also works when the site is not at the domain's root."""
    if from_path.endswith(".html"):
        # A not-found page is shown at whatever address was asked for, so only links from the root work.
        return "/" + to_path
    return "../" * from_path.count("/") + to_path or "./"


def output_file(path):
    return OUT / path if path.endswith(".html") else OUT / path / "index.html"


def version():
    return tomllib.loads(read(REPO / "apps/linux/pyproject.toml"))["project"]["version"]


def build(strict, release):
    config = tomllib.loads(read(SRC / "site.toml"))
    strings = tomllib.loads(read(SRC / "strings.toml"))
    for lang in LANGS:
        missing = set().union(*(strings[other] for other in LANGS)) - set(strings[lang])
        if missing:
            fail(f"strings.toml: [{lang}] is missing {', '.join(sorted(missing))}")

    ids = sorted({path.name.split(".")[0] for path in (SRC / "pages").glob("*.html")})
    pages = {}
    for page_id in ids:
        for lang in LANGS:
            path = for_language(SRC / "pages", page_id, lang)
            meta, body = split_page(path)
            meta = {key: render(value, strings[lang], lang, path.name) for key, value in meta.items()}
            pages[page_id, lang] = (path.name, meta, body)

    contact = config["contact"]
    unfilled = sorted(key for key, value in contact.items() if not value)
    if unfilled:
        note = f"src/site.toml has no contact {', '.join(unfilled)}: the legal notice shows placeholders"
        if strict:
            fail(note)
        print(f"WARNING: {note}")

    if OUT.exists():
        shutil.rmtree(OUT)
    OUT.mkdir()
    shutil.copy(SRC / "style.css", OUT)
    shutil.copy(SRC / "site.js", OUT)
    shutil.copy(SRC / "qr.svg", OUT)
    shutil.copy(SRC / "_headers", OUT)
    shutil.copy(REPO / "assets/icon.svg", OUT)
    shutil.copytree(SRC / "fonts", OUT / "fonts")

    layout = read(SRC / "layout.html")
    urls = []
    for (page_id, lang), (name, meta, body) in pages.items():
        here = meta["path"]
        other = next(code for code in LANGS if code != lang)
        values = dict(strings[lang])
        values.update({f"contact_{key}": value or f"[{key.upper()}]" for key, value in contact.items()})
        values.update({f"contact_{key.removesuffix('_' + lang)}": value for key, value in contact.items() if key.endswith("_" + lang) and value})
        values.update({f"link_{target}": relative(here, pages[target, lang][1]["path"]) for target in ids})
        values.update({f"abs_{code}": config["url"] + pages[page_id, code][1]["path"] for code in LANGS})
        files = f"https://github.com/{config['repository']}/releases/download/v{release}"
        values.update({f"file_{key}": f"{files}/{name.format(version=release)}" for key, name in config["downloads"].items()})
        values.update(
            lang=lang,
            root=relative(here, ""),
            version=release,
            repository=f"https://github.com/{config['repository']}",
            title=meta["title"],
            description=meta["description"],
            head=meta.get("head", ""),
            canonical=config["url"] + here,
            other_link=relative(here, pages["home" if here.endswith(".html") else page_id, other][1]["path"]),
            download="#download" if page_id == "home" else relative(here, pages["home", lang][1]["path"]) + "#download",
            page=page_id,
            content=body,
        )
        if here.endswith(".html"):
            layout_for_page = layout.replace("{{> head-links}}", '<meta name="robots" content="noindex">')
        else:
            layout_for_page = layout
        html = render(layout_for_page, values, lang, name)
        target = output_file(here)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(html, encoding="utf-8")
        if not here.endswith(".html"):
            urls.append(config["url"] + here)

    sitemap = "".join(f"  <url><loc>{url}</loc></url>\n" for url in sorted(urls))
    (OUT / "sitemap.xml").write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
        f"{sitemap}</urlset>\n",
        encoding="utf-8",
    )
    (OUT / "robots.txt").write_text(f"User-agent: *\nAllow: /\n\nSitemap: {config['url']}sitemap.xml\n", encoding="utf-8")
    print(f"Built {len(urls)} pages for Beamcam {release} into {OUT.relative_to(REPO)}/")


def serve():
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(OUT))
    with http.server.ThreadingHTTPServer(("127.0.0.1", 8000), handler) as server:
        print("Open http://localhost:8000 (Ctrl+C stops it)")
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    release = sys.argv[sys.argv.index("--version") + 1].removeprefix("v") if "--version" in sys.argv else version()
    if not re.fullmatch(r"\d+\.\d+\.\d+", release):
        fail(f"'{release}' is not a version like 0.3.0")
    build(strict="--strict" in sys.argv, release=release)
    if "--serve" in sys.argv:
        serve()
