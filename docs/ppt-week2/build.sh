#!/usr/bin/env bash
# 优小智 第 2 周进度汇报 PPT 一键构建（幂等，可重复执行）
#
#   ./build.sh
#
# 产物：第一周文档汇报.pptx（本目录）
# 逻辑：slides.md（16 页，--- 分页）
#        ├─ 本机有 mmdc  → mermaid 代码块渲染成 png 后内联
#        └─ 没有 mmdc / 渲染失败 → 退化为该图的"文字版要点"（写在 slides.md 的 <!-- FALLBACK: --> 注释里）
# 任何一步失败都不会留下半成品：先在临时目录生成，成功后再覆盖目标文件。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

SRC="slides.md"
OUT="$ROOT/../../第二周进度汇报.pptx"

if ! command -v pandoc >/dev/null 2>&1; then
  echo "ERROR: 找不到 pandoc，请先安装（pacman -S pandoc）" >&2
  exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: 找不到 python3" >&2
  exit 1
fi

WORK="$(mktemp -d /tmp/opencode/knowcache-ppt.XXXXXX)"
trap 'rm -rf "$WORK"' EXIT

# 1) 处理 mermaid：有 mmdc 就渲染成图，没有就用 FALLBACK 文字版
MMDc_BIN="$(command -v mmdc || true)"
export MMDc_BIN WORK SRC
MMD_CFG="$ROOT/mermaid-config.json"
export MMD_CFG
python3 - <<'PY'
import os, re, struct, subprocess, sys

src = os.environ["SRC"]
work = os.environ["WORK"]
mmdc = os.environ.get("MMDc_BIN", "").strip()

text = open(src, encoding="utf-8").read()
pattern = re.compile(
    r"```mermaid\n(.*?)```\n(?:[ \t]*\n)?(<!-- FALLBACK:\n(.*?)-->\n)?",
    re.S,
)

count = [0]
rendered = [0]

def png_size(path):
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    w, h = struct.unpack(">II", head[16:24])
    return w, h

def fallback_body(fb):
    # 注释里写的是 markdown 要点，去掉每行首尾空白
    if not fb:
        return ""
    return "\n".join(line.rstrip() for line in fb.strip("\n").splitlines()) + "\n"

def replace(m):
    code, _raw, fb = m.group(1), m.group(2), m.group(3)
    count[0] += 1
    idx = count[0]
    body = fallback_body(fb)
    if mmdc:
        mmd = os.path.join(work, "diagram-%d.mmd" % idx)
        png = os.path.join(work, "diagram-%d.png" % idx)
        open(mmd, "w", encoding="utf-8").write(code)
        try:
            proc = subprocess.run(
                [mmdc, "-i", mmd, "-o", png, "-b", "transparent",
                 "-c", os.environ["MMD_CFG"], "-s", "2", "--size", "1400"],
                check=True, timeout=180,
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
            )
            size = png_size(png)
            if not size:
                raise RuntimeError("not a png")
            # 幻灯片 10in x 5.625in：给标题留位，图限 9.0in 宽 / 4.3in 高
            w_in, h_in = 10.4, 4.55
            px_w, px_h = size
            width = min(w_in, h_in * px_w / px_h)
            rendered[0] += 1
            return "\n![](%s){width=%.2fin}\n\n" % (png, width)
        except Exception as exc:  # 渲染失败 → 退化为文字版
            detail = ""
            if isinstance(exc, subprocess.CalledProcessError) and exc.output:
                detail = str(exc.output).strip().splitlines()[-1][:200]
            print("  ! mmdc 渲染第 %d 张图失败（%s%s），退化为文字版"
                  % (idx, exc, ("；" + detail) if detail else ""),
                  file=sys.stderr)
    if body:
        return "\n" + body + "\n"
    # 连 FALLBACK 都没有：保留代码块当纯文本，绝不卡住构建
    return "\n```text\n%s```\n\n" % code

built = pattern.sub(replace, text)
# 兜底：任何残留的 FALLBACK 注释一律丢掉
built = re.sub(r"<!--\s*FALLBACK:.*?-->\s*", "", built, flags=re.S)

out_md = os.path.join(work, "slides-built.md")
open(out_md, "w", encoding="utf-8").write(built)
print("mermaid 块 %d 个，成功渲染 %d 张图（mmdc: %s）"
      % (count[0], rendered[0], mmdc or "未安装"))
PY

# 2) pandoc 生成 pptx（临时文件成功后再覆盖，保证幂等）
pandoc "$WORK/slides-built.md" -t pptx --resource-path="$WORK" -o "$WORK/raw.pptx"

# 3) 科技风主题后处理（背景 / 封面 / 表格 / callout / 页脚）
python3 theme.py "$WORK/raw.pptx" "$WORK/out.pptx"
mv -f "$WORK/out.pptx" "$OUT"

echo "OK: 已生成 $OUT"
ls -la "$OUT"
