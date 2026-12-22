#!/usr/bin/env bash
# 从 GitHub Release 生成官网静态元数据 JSON，并原子发布到官网服务器。
# 所有部署参数均通过环境变量注入，不在仓库内保存任何敏感配置。
set -euo pipefail

REPO="JanKinAnn/fapiao-box"
OWNER="JanKinAnn"
REPO_NAME="fapiao-box"
WEBSITE_JSON="https://fpbox.email/releases/latest.json"
ASSET_PREFIX="https://github.com/${OWNER}/${REPO_NAME}/releases/download/"
RELEASE_URL_PREFIX="https://github.com/${OWNER}/${REPO_NAME}/releases/tag/"
OUT="${METADATA_OUT:-dist/latest.json}"
TAG="${TAG:-}"
DRY_RUN="${DRY_RUN:-false}"
ALLOW_NON_LATEST="${ALLOW_NON_LATEST:-false}"

log() { printf '[sync-release-metadata] %s\n' "$*"; }
fail() { printf '[sync-release-metadata] ERROR: %s\n' "$*" >&2; exit 1; }

is_true() {
  case "$(printf '%s' "${1:-}" | tr '[:upper:]' '[:lower:]')" in
    true|1|yes) return 0 ;;
    *) return 1 ;;
  esac
}

for tool in gh python3 curl ssh; do
  command -v "$tool" >/dev/null 2>&1 || fail "缺少命令：$tool"
done
[ -n "${GH_TOKEN:-}" ] || fail "GH_TOKEN 未设置"

WORKDIR="$(mktemp -d)"
cleanup() {
  rm -rf "$WORKDIR"
}
trap cleanup EXIT

log "查询 GitHub 最新 Release"
LATEST_TAG="$(gh api "repos/${REPO}/releases/latest" --jq .tag_name)"
[ -n "$LATEST_TAG" ] || fail "无法获取最新 Release 标签"
if [ -z "$TAG" ]; then
  TAG="$LATEST_TAG"
else
  case "$TAG" in
    v*) ;;
    *) TAG="v${TAG}" ;;
  esac
fi
if ! printf '%s' "$TAG" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
  fail "标签格式非法：$TAG（应为 vX.Y.Z）"
fi
if [ "$TAG" != "$LATEST_TAG" ] && ! is_true "$ALLOW_NON_LATEST"; then
  fail "目标标签 $TAG 不是 GitHub 最新 Release（$LATEST_TAG）；如确需覆盖请显式开启 allow_non_latest"
fi

log "读取 Release 信息：$TAG"
RELEASE_JSON=""
for attempt in 1 2 3 4 5; do
  if RELEASE_JSON="$(gh api "repos/${REPO}/releases/tags/${TAG}" 2>/dev/null)"; then
    break
  fi
  sleep 2
done
[ -n "$RELEASE_JSON" ] || fail "无法读取 Release：$TAG"
printf '%s' "$RELEASE_JSON" > "$WORKDIR/release.json"

VERSION_FILE="$WORKDIR/version.txt"
if gh api "repos/${REPO}/contents/android/version.properties?ref=${TAG}" \
  -H "Accept: application/vnd.github.raw+json" > "$WORKDIR/version.properties" 2>/dev/null; then
  log "读取标签对应 android/version.properties"
  python3 - "$WORKDIR/version.properties" "$VERSION_FILE" <<'PY'
import re, sys
text = open(sys.argv[1], encoding='utf-8').read()
def get(key):
    m = re.search(r'^' + key + r'\s*=\s*(\S+)\s*$', text, re.MULTILINE)
    if not m:
        raise SystemExit(f'version.properties 缺少 {key}')
    return m.group(1)
name = get('VERSION_NAME')
build = get('BUILD_NUMBER')
if not re.fullmatch(r'\d+\.\d+\.\d+', name):
    raise SystemExit(f'VERSION_NAME 格式非法：{name}')
if not re.fullmatch(r'[1-9]\d*', build):
    raise SystemExit(f'BUILD_NUMBER 格式非法：{build}')
open(sys.argv[2], 'w', encoding='utf-8').write(f'version: {name}+{build}\n')
PY
else
  log "（旧版 tag）读取 pubspec.yaml"
  if ! gh api "repos/${REPO}/contents/pubspec.yaml?ref=${TAG}" \
    -H "Accept: application/vnd.github.raw+json" > "$WORKDIR/pubspec.yaml"; then
    fail "无法读取 $TAG 的 version.properties 或 pubspec.yaml"
  fi
  cp "$WORKDIR/pubspec.yaml" "$VERSION_FILE"
fi

log "下载 Release 的 SHA256SUMS.txt"
for attempt in 1 2 3 4 5; do
  if gh release download "$TAG" --repo "$REPO" --pattern SHA256SUMS.txt \
    --dir "$WORKDIR" --clobber >/dev/null 2>&1; then
    break
  fi
  if [ "$attempt" -eq 5 ]; then
    fail "无法下载 Release 资产 SHA256SUMS.txt"
  fi
  sleep 2
done
[ -f "$WORKDIR/SHA256SUMS.txt" ] || fail "SHA256SUMS.txt 不存在"

mkdir -p "$(dirname "$OUT")"
log "生成元数据 JSON：$OUT"
python3 - "$WORKDIR/release.json" "$WORKDIR/version.txt" "$WORKDIR/SHA256SUMS.txt" "$OUT" "$TAG" "$ASSET_PREFIX" "$RELEASE_URL_PREFIX" <<'PY'
import json
import re
import sys
from pathlib import Path

release_path, pubspec_path, sums_path, out_path, tag, asset_prefix, release_prefix = sys.argv[1:8]
release = json.loads(Path(release_path).read_text(encoding='utf-8'))
if release.get('tag_name') != tag:
    raise SystemExit(f"Release 标签不一致：{release.get('tag_name')} != {tag}")

pubspec = Path(pubspec_path).read_text(encoding='utf-8')
match = re.search(r'^version:\s*([^\s#]+)', pubspec, re.MULTILINE)
if not match:
    raise SystemExit('版本文件未找到 version 字段')
full_version = match.group(1)
if '+' not in full_version:
    raise SystemExit(f'版本缺少 +build 号：{full_version}')
version_name, build_text = full_version.split('+', 1)
if not build_text.isdigit() or not version_name:
    raise SystemExit(f'版本格式非法：{full_version}')
build_number = int(build_text)
if tag != f'v{version_name}':
    raise SystemExit(f'标签与版本不一致：{tag} != v{version_name}')

sums = {}
for line in Path(sums_path).read_text(encoding='utf-8').splitlines():
    line = line.strip()
    if not line:
        continue
    parts = line.split()
    if len(parts) < 2:
        continue
    digest, filename = parts[0].lower(), parts[-1].lstrip('*')
    if re.fullmatch(r'[0-9a-f]{64}', digest):
        sums[filename] = digest

assets_by_name = {}
for item in release.get('assets') or []:
    if isinstance(item, dict) and isinstance(item.get('name'), str):
        assets_by_name[item['name']] = item

mirrors = [
    'https://ghfast.top/',
    'https://v6.gh-proxy.org/',
    'https://hk.gh-proxy.org/',
    'https://cdn.gh-proxy.org/',
    'https://edgeone.gh-proxy.org/',
]

assets = {}
for key, filename, offset in (
    ('arm64-v8a', 'fapiao-box-arm64-v8a.apk', 2000),
    ('x86_64', 'fapiao-box-x86_64.apk', 4000),
):
    asset = assets_by_name.get(filename)
    if not asset:
        raise SystemExit(f'Release 缺少资产：{filename}')
    digest = sums.get(filename)
    if not digest:
        raise SystemExit(f'SHA256SUMS.txt 缺少：{filename}')
    size = asset.get('size')
    if not isinstance(size, int) or size <= 0:
        raise SystemExit(f'资产大小非法：{filename}={size!r}')
    url = asset.get('browser_download_url') or f'{asset_prefix}{tag}/{filename}'
    if not isinstance(url, str) or not url.startswith(asset_prefix):
        raise SystemExit(f'资产 URL 前缀不符合预期：{url!r}')
    assets[key] = {
        'file': filename,
        'version_code': offset + build_number,
        'sha256': digest,
        'size': size,
        'url': url,
    }

release_url = release.get('html_url') or f'{release_prefix}{tag}'
if not isinstance(release_url, str) or not release_url.startswith(release_prefix):
    release_url = f'{release_prefix}{tag}'

data = {
    'schema': 1,
    'version': version_name,
    'tag': tag,
    'published_at': release.get('published_at') or '',
    'notes': release.get('body') or '',
    'release_url': release_url,
    'assets': assets,
    'mirrors': mirrors,
}

out = Path(out_path)
out.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
PY

python3 - "$OUT" "$TAG" <<'PY'
import json
import re
import sys
from pathlib import Path

data = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
if data.get('schema') != 1:
    raise SystemExit('schema 必须为 1')
if data.get('tag') != sys.argv[2]:
    raise SystemExit('tag 不匹配')
if not re.fullmatch(r'\d+\.\d+\.\d+', str(data.get('version', ''))):
    raise SystemExit('version 非法')
for key in ('arm64-v8a', 'x86_64'):
    asset = (data.get('assets') or {}).get(key)
    if not isinstance(asset, dict):
        raise SystemExit(f'缺少 assets.{key}')
    if not isinstance(asset.get('version_code'), int) or asset['version_code'] <= 0:
        raise SystemExit(f'assets.{key}.version_code 非法')
    if not re.fullmatch(r'[0-9a-f]{64}', str(asset.get('sha256', ''))):
        raise SystemExit(f'assets.{key}.sha256 非法')
    if not isinstance(asset.get('size'), int) or asset['size'] <= 0:
        raise SystemExit(f'assets.{key}.size 非法')
    if not str(asset.get('url', '')).startswith('https://github.com/JanKinAnn/fapiao-box/releases/download/'):
        raise SystemExit(f'assets.{key}.url 非法')
for mirror in data.get('mirrors') or []:
    if not isinstance(mirror, str) or not mirror.startswith('https://'):
        raise SystemExit('mirrors 必须为 https URL')
    host = mirror.split('/', 3)[2]
    if host != 'ghfast.top' and not host.endswith('.gh-proxy.org'):
        raise SystemExit(f'mirrors 主机不在白名单：{host}')
PY

# 防覆盖保护：未显式允许时，不允许用更旧版本覆盖官网已有 JSON。
LIVE_TMP="$WORKDIR/live.json"
if curl -fsS --max-time 8 "${WEBSITE_JSON}?t=$(date +%s)" -o "$LIVE_TMP" 2>/dev/null; then
  python3 - "$LIVE_TMP" "$TAG" "$ALLOW_NON_LATEST" <<'PY'
import json
import re
import sys
from pathlib import Path

live_path, target_tag, allow = sys.argv[1:4]
try:
    live = json.loads(Path(live_path).read_text(encoding='utf-8'))
except Exception:
    sys.exit(0)

def parse(v):
    return [int(x) for x in re.findall(r'\d+', str(v))[:3]]

def pad(v):
    return v + [0] * (3 - len(v))

live_tag = str(live.get('tag') or '')
if re.fullmatch(r'v\d+\.\d+\.\d+', live_tag):
    if pad(parse(live_tag)) > pad(parse(target_tag)) and allow.lower() not in ('true', '1', 'yes'):
        raise SystemExit(f'官网当前版本 {live_tag} 高于目标版本 {target_tag}，拒绝降级覆盖')
PY
fi

if is_true "$DRY_RUN"; then
  log "DRY_RUN 模式，跳过服务器上传。生成文件：$OUT"
  exit 0
fi

for name in SITE_DEPLOY_HOST SITE_DEPLOY_PORT SITE_DEPLOY_USER SITE_DEPLOY_PATH SITE_DEPLOY_SSH_KEY SITE_DEPLOY_KNOWN_HOSTS; do
  [ -n "${!name:-}" ] || fail "缺少部署配置：$name"
done
[[ "$SITE_DEPLOY_PORT" =~ ^[0-9]+$ ]] || fail "SITE_DEPLOY_PORT 非法"
[[ "$SITE_DEPLOY_HOST" =~ ^[A-Za-z0-9.-]+$ ]] || fail "SITE_DEPLOY_HOST 非法"
[[ "$SITE_DEPLOY_USER" =~ ^[A-Za-z0-9._-]+$ ]] || fail "SITE_DEPLOY_USER 非法"
[[ "$SITE_DEPLOY_PATH" =~ ^/[A-Za-z0-9._/-]+$ ]] || fail "SITE_DEPLOY_PATH 非法"

SSH_DIR="$WORKDIR/ssh"
mkdir -p "$SSH_DIR"
chmod 700 "$SSH_DIR"
KEY_FILE="$SSH_DIR/deploy_key"
KNOWN_HOSTS_FILE="$SSH_DIR/known_hosts"
printf '%s\n' "$SITE_DEPLOY_SSH_KEY" > "$KEY_FILE"
printf '%s\n' "$SITE_DEPLOY_KNOWN_HOSTS" > "$KNOWN_HOSTS_FILE"
chmod 600 "$KEY_FILE" "$KNOWN_HOSTS_FILE"

SSH_OPTS=(
  -i "$KEY_FILE"
  -o BatchMode=yes
  -o IdentitiesOnly=yes
  -o StrictHostKeyChecking=yes
  -o UserKnownHostsFile="$KNOWN_HOSTS_FILE"
  -o ConnectTimeout=10
)
SSH_CMD=(ssh -p "$SITE_DEPLOY_PORT" "${SSH_OPTS[@]}")
SCP_CMD=(scp -P "$SITE_DEPLOY_PORT" "${SSH_OPTS[@]}")
TARGET="${SITE_DEPLOY_USER}@${SITE_DEPLOY_HOST}"
REL="${SITE_DEPLOY_PATH%/}/releases"

rollback_remote() {
  "${SSH_CMD[@]}" "$TARGET" bash -s -- "$REL" <<'REMOTE'
set -euo pipefail
REL="$1"
if [ -f "$REL/latest.json.bak" ]; then
  if [ "$(id -u)" = "0" ]; then
    install -o 1000 -g 1000 -m 644 "$REL/latest.json.bak" "$REL/.latest.json.restore"
  else
    install -m 644 "$REL/latest.json.bak" "$REL/.latest.json.restore"
  fi
  mv -f "$REL/.latest.json.restore" "$REL/latest.json"
else
  rm -f "$REL/latest.json"
fi
rm -f "$REL/.latest.json.upload" "$REL/.latest.json.tmp"
REMOTE
}

log "准备服务器目录"
"${SSH_CMD[@]}" "$TARGET" bash -s -- "$REL" <<'REMOTE'
set -euo pipefail
REL="$1"
mkdir -p "$REL"
if [ "$(id -u)" = "0" ]; then
  chown 1000:1000 "$REL"
  chmod 755 "$REL"
fi
REMOTE

log "上传元数据 JSON"
"${SCP_CMD[@]}" "$OUT" "$TARGET:$REL/.latest.json.upload" >/dev/null

log "服务器校验并原子替换 latest.json"
"${SSH_CMD[@]}" "$TARGET" bash -s -- "$REL" <<'REMOTE'
set -euo pipefail
REL="$1"
UP="$REL/.latest.json.upload"
python3 - "$UP" <<'PY'
import json
import re
import sys
from pathlib import Path

data = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
if data.get('schema') != 1:
    raise SystemExit('schema 必须为 1')
if not isinstance(data.get('tag'), str) or not re.fullmatch(r'v\d+\.\d+\.\d+', data['tag']):
    raise SystemExit('tag 非法')
if not isinstance(data.get('version'), str) or not re.fullmatch(r'\d+\.\d+\.\d+', data['version']):
    raise SystemExit('version 非法')
assets = data.get('assets')
if not isinstance(assets, dict):
    raise SystemExit('assets 非法')
for key in ('arm64-v8a', 'x86_64'):
    asset = assets.get(key)
    if not isinstance(asset, dict):
        raise SystemExit(f'缺少 assets.{key}')
    if not isinstance(asset.get('version_code'), int) or asset['version_code'] <= 0:
        raise SystemExit(f'assets.{key}.version_code 非法')
    if not re.fullmatch(r'[0-9a-f]{64}', str(asset.get('sha256', ''))):
        raise SystemExit(f'assets.{key}.sha256 非法')
    if not isinstance(asset.get('size'), int) or asset['size'] <= 0:
        raise SystemExit(f'assets.{key}.size 非法')
    if not isinstance(asset.get('url'), str) or not asset['url'].startswith('https://github.com/JanKinAnn/fapiao-box/releases/download/'):
        raise SystemExit(f'assets.{key}.url 非法')
mirrors = data.get('mirrors')
if not isinstance(mirrors, list):
    raise SystemExit('mirrors 非法')
for mirror in mirrors:
    if not isinstance(mirror, str) or not mirror.startswith('https://'):
        raise SystemExit('mirror 必须为 https URL')
    host = mirror.split('/', 3)[2]
    if host != 'ghfast.top' and not host.endswith('.gh-proxy.org'):
        raise SystemExit(f'mirror 主机不在白名单：{host}')
PY
if [ -f "$REL/latest.json" ]; then
  cp -a "$REL/latest.json" "$REL/latest.json.bak"
else
  rm -f "$REL/latest.json.bak"
fi
if [ "$(id -u)" = "0" ]; then
  install -o 1000 -g 1000 -m 644 "$UP" "$REL/.latest.json.tmp"
else
  install -m 644 "$UP" "$REL/.latest.json.tmp"
fi
mv -f "$REL/.latest.json.tmp" "$REL/latest.json"
rm -f "$UP"
REMOTE

log "公网自检"
if ! SELF_BODY="$(curl -fsS --max-time 15 "${WEBSITE_JSON}?t=$(date +%s)")"; then
  log "公网读取失败，回滚上次版本"
  rollback_remote || true
  fail "公网自检失败：无法访问 ${WEBSITE_JSON}"
fi
printf '%s' "$SELF_BODY" > "$WORKDIR/self.json"
if ! python3 - "$WORKDIR/self.json" "$TAG" <<'PY'
import json
import sys
from pathlib import Path

data = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
if data.get('tag') != sys.argv[2]:
    raise SystemExit(f"公网 tag 不匹配：{data.get('tag')} != {sys.argv[2]}")
for key in ('arm64-v8a', 'x86_64'):
    if key not in (data.get('assets') or {}):
        raise SystemExit(f'公网 JSON 缺少 assets.{key}')
PY
then
  log "公网内容校验失败，回滚上次版本"
  rollback_remote || true
  fail "公网自检失败：JSON 内容与目标不一致"
fi

CONTENT_TYPE="$(curl -fsSI --max-time 10 -H 'Cache-Control: no-cache' "${WEBSITE_JSON}?t=$(date +%s)" \
  | tr -d '\r' | awk -F': ' 'tolower($1)=="content-type"{print $2}' | tail -n1 || true)"
case "$CONTENT_TYPE" in
  application/json*) log "Content-Type: $CONTENT_TYPE" ;;
  *)
    log "Content-Type 非 application/json（$CONTENT_TYPE），回滚上次版本"
    rollback_remote || true
    fail "公网自检失败：Content-Type 非 application/json"
    ;;
esac
log "同步完成：${WEBSITE_JSON} -> ${TAG}"
