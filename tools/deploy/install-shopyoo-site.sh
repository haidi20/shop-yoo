#!/usr/bin/env bash
# Idempotent installer for the ShopYoo legal/info pages on the Sumopod VPS.
#
# Runs on the VPS. Expects the static site already copied to $SITE_SRC
# (web/shopyoo in the repo) and writes it to $SITE_ROOT, then makes sure the
# nginx site serving haidinata.my.id exposes it under /shopyoo/.
#
# Env:
#   SITE_SRC   source directory (default /tmp/shopyoo-web)
#   SITE_ROOT  destination (default /var/www/shopyoo)
#   NGINX_SITE nginx site file (default /etc/nginx/sites-available/portfolio)
#   WEB_USER   owner of the files (default ubuntu)
#
# Uses `sudo -n`: the deploy user must have NOPASSWD sudo (this VPS does).
set -euo pipefail

SITE_SRC="${SITE_SRC:-/tmp/shopyoo-web}"
SITE_ROOT="${SITE_ROOT:-/var/www/shopyoo}"
NGINX_SITE="${NGINX_SITE:-/etc/nginx/sites-available/portfolio}"
WEB_USER="${WEB_USER:-ubuntu}"
SUDO="sudo -n"

if [ ! -d "$SITE_SRC" ]; then
  echo "source directory missing: $SITE_SRC" >&2
  exit 1
fi

$SUDO mkdir -p "$SITE_ROOT"
$SUDO rsync -a --delete --exclude '.DS_Store' "$SITE_SRC"/ "$SITE_ROOT"/
$SUDO chown -R "$WEB_USER":www-data "$SITE_ROOT"
$SUDO find "$SITE_ROOT" -type d -exec chmod 755 {} +
$SUDO find "$SITE_ROOT" -type f -exec chmod 644 {} +
$SUDO find "$SITE_ROOT" -name '._*' -delete || true

$SUDO python3 - "$NGINX_SITE" <<'PY'
import io, os, sys

path = sys.argv[1]
if not os.path.isfile(path):
    print(f"nginx site not found: {path}", file=sys.stderr)
    sys.exit(1)

block = """    # Halaman legal & info ShopYoo (statis). Wajib untuk OAuth consent screen.
    location = /shopyoo { return 301 /shopyoo/; }
    location ^~ /shopyoo/ {
        alias /var/www/shopyoo/;
        index index.html;
        try_files $uri $uri/ /shopyoo/index.html;
        charset utf-8;
        add_header X-Content-Type-Options nosniff;
    }
"""

with io.open(path, encoding="utf-8") as handle:
    text = handle.read()

if "^~ /shopyoo/" in text:
    print("nginx already exposes /shopyoo/")
    sys.exit(0)

marker = "    location ~* \\.(js|css|png|jpg|jpeg|gif|svg|ico|webp|woff2?)$ {"
if marker not in text:
    print("anchor block not found; refusing to guess", file=sys.stderr)
    sys.exit(2)

with io.open(path, "w", encoding="utf-8") as handle:
    handle.write(text.replace(marker, block + "\n" + marker, 1))
print("nginx patched with /shopyoo/")
PY

$SUDO nginx -t
$SUDO systemctl reload nginx
echo "site installed: $SITE_ROOT"
