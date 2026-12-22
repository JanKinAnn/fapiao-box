#!/usr/bin/env bash
# 公开仓库防泄露检查：在提交或 CI 构建前运行。
# 用法：git add -A && bash scripts/check-public-repo.sh
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null || true)"
if [ -z "$ROOT" ]; then
  echo "ERROR: 当前目录不是 git 仓库" >&2
  exit 1
fi
cd "$ROOT"

if [ "$(basename "$ROOT")" != "fapiao-box" ]; then
  echo "ERROR: 公开仓库目录名必须为 fapiao-box，当前为: $ROOT" >&2
  exit 1
fi
if [ -d /home/tyco ] && [ "$ROOT" != "/home/tyco/fapiao/fapiao-box" ]; then
  echo "ERROR: 本地公开仓库必须位于 /home/tyco/fapiao/fapiao-box，当前为: $ROOT" >&2
  exit 1
fi

mapfile -t FILES < <(git ls-files)
if [ "${#FILES[@]}" -eq 0 ]; then
  echo "ERROR: 没有已跟踪文件，请先 git add" >&2
  exit 1
fi

fail=0

# 1) 路径检查：私有目录、测试资料、签名与本地配置绝不能入库
for f in "${FILES[@]}"; do
  case "$f" in
    fapiao-server/*|mail/*|site/*|old/*|test/*|integration_test/*|docs/*|发票样例/*|测试支付凭证/*|.superpowers/*|邮箱测试.txt|*/key.properties|key.properties|*/local.properties|local.properties|*.jks|*.keystore|*.p12|*.pem|*.key|.env|.env.*)
      echo "FORBIDDEN PATH: $f" >&2
      fail=1
      ;;
  esac
done

# 2) 内容检查：服务器地址、真实邮箱域名、部署路径、私钥、已知口令片段
PATTERN='180\.76\.168\.127|10\.0\.2\.2|api\.fpbox\.email|r1\.pw|root@fpbox\.email|/opt/1panel/www/sites|fpbox_site|BEGIN [A-Z ]*PRIVATE KEY'
HITS="$(grep -InE --exclude=check-public-repo.sh "$PATTERN" "${FILES[@]}" 2>/dev/null || true)"
if [ -n "$HITS" ]; then
  echo "FORBIDDEN CONTENT (敏感地址/密钥):" >&2
  echo "$HITS" >&2
  fail=1
fi

# 3) 签名与本地配置赋值检查（文档示例、CI 变量与 Gradle 属性读取除外）
PATTERN_CONFIG='(storePassword|keyPassword)\s*=\s*(?!\$|keystoreProperties)[^[:space:]#]+'
HITS2="$(grep -InP --exclude=check-public-repo.sh --exclude=README.md --exclude=THIRD_PARTY_NOTICES.md "$PATTERN_CONFIG" "${FILES[@]}" 2>/dev/null || true)"
if [ -n "$HITS2" ]; then
  echo "FORBIDDEN CONTENT (疑似签名密码赋值):" >&2
  echo "$HITS2" >&2
  fail=1
fi

# 4) 必须包含的文件
for required in README.md LICENSE THIRD_PARTY_NOTICES.md .gitignore android/app/build.gradle.kts android/version.properties android/gradlew; do
  if [ ! -f "$required" ]; then
    echo "MISSING REQUIRED FILE: $required" >&2
    fail=1
  fi
done

if [ "$fail" -ne 0 ]; then
  echo "公开仓库检查失败，请修复后再提交。" >&2
  exit 1
fi
echo "公开仓库检查通过：${#FILES[@]} 个已跟踪文件未发现禁止路径或敏感内容。"