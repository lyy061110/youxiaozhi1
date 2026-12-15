#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第二周进度汇报 · 科技风主题后处理

pandoc 只负责"结构"（标题 / 表格 / 图片 / 引用），本脚本负责"外观"：
  - 生成暗色科技风背景图（PIL，缓存）
  - 封面 / 尾页改造成 hero 版式
  - 常规页：kicker + 标题 + 导引线 + 页脚 + 页码
  - 表格：暗色表头、斑马行、细分割线、统一字号
  - 引用块：改造为高亮 callout 卡片
  - "产出 / 待确认"：双卡片两栏

用法：theme.py in.pptx out.pptx
"""
import os
import re
import sys
import tempfile

from PIL import Image, ImageDraw, ImageFilter
from lxml import etree
from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.util import Emu, Inches, Pt

# ---------------------------------------------------------------- palette
BG0 = "05080F"
BG1 = "0C1526"
CYAN = "22D3EE"
INDIGO = "818CF8"
TEXT = "E7EEF9"
MUTED = "8FA3BF"
DIM = "5F7391"
LINE = "1B2A42"
PANEL = "0E1729"
PANEL_HI = "132138"

FONT = "Source Han Sans CN"


KICKERS = [
    "PROJECT 02  ·  WEEK 02",
    "OBJECTIVES  ·  STAGE 2–3",
    "DELIVERABLES  ·  PACKAGE",
    "ARCHITECTURE  ·  REQUEST FLOW",
    "MODULE MATRIX  ·  8 MODULES",
    "REST ENDPOINTS  ·  25 ROUTES",
    "AUTH & STATE MACHINE  ·  GUARDRAILS",
    "TEST MATRIX  ·  35 CASES",
    "TEST EXECUTION  ·  JUNIT + CURL",
    "CURL DEMO  ·  9 STEPS",
    "DATA REUSE  ·  ENGINEERING RULES",
    "ISSUES & FIXES  ·  RISK CONTROL",
    "NEXT WEEK  ·  PLAN",
    "THANK YOU",
]

SW, SH = 13.333, 7.5  # pandoc 输出为 10x5.625，统一按 16:9 处理


def rgb(h):
    return RGBColor.from_string(h)


# ---------------------------------------------------------------- background
def _gradient(w, h, c0, c1):
    a = Image.new("RGB", (1, h))
    d = ImageDraw.Draw(a)
    c0 = tuple(int(c0[i:i + 2], 16) for i in (0, 2, 4))
    c1 = tuple(int(c1[i:i + 2], 16) for i in (0, 2, 4))
    for y in range(h):
        t = y / max(1, h - 1)
        t = t ** 0.85
        d.point((0, y), tuple(int(c0[i] + (c1[i] - c0[i]) * t) for i in range(3)))
    return a.resize((w, h))


def _glow(w, h, cx, cy, rad, color, alpha):
    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad],
              fill=tuple(int(color[i:i + 2], 16) for i in (0, 2, 4)) + (alpha,))
    return layer.filter(ImageFilter.GaussianBlur(rad * 0.55))


def make_bg(path, w=1920, h=1080, hero=False, closing=False):
    if os.path.exists(path):
        return
    img = _gradient(w, h, "05080F", "0B1424").convert("RGBA")
    img.alpha_composite(_glow(w, h, int(w * (0.80 if not hero else 0.72)),
                              int(h * 0.18), 620, "22D3EE", 46 if not hero else 74))
    img.alpha_composite(_glow(w, h, int(w * 0.10), int(h * 0.95), 700,
                              "4F46E5", 40 if not hero else 62))

    # 细网格
    grid = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grid)
    step = 60
    for x in range(0, w, step):
        gd.line([(x, 0), (x, h)], fill=(120, 160, 210, 8), width=1)
    for y in range(0, h, step):
        gd.line([(0, y), (w, y)], fill=(120, 160, 210, 8), width=1)
    img.alpha_composite(grid)

    if hero or closing:
        # 右侧同心弧线，科技感几何
        arc = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        ad = ImageDraw.Draw(arc)
        ox, oy = int(w * 0.86), int(h * 0.55)
        for i, r in enumerate([240, 360, 500, 660, 840]):
            a = 60 if i == 0 else 34 - i * 4
            ad.arc([ox - r, oy - r, ox + r, oy + r], 150, 330,
                   fill=(34, 211, 238, max(a, 8)), width=2)
        img.alpha_composite(arc.filter(ImageFilter.GaussianBlur(0.6)))

    # 暗角
    vig = Image.new("L", (w, h), 0)
    vd = ImageDraw.Draw(vig)
    vd.ellipse([-int(w * 0.25), -int(h * 0.35), int(w * 1.25), int(h * 1.35)], fill=90)
    vig = vig.filter(ImageFilter.GaussianBlur(220))
    dark = Image.new("RGBA", (w, h), (0, 0, 0, 255))
    dark.putalpha(Image.eval(vig, lambda v: int((90 - v) * 1.25)))
    img.alpha_composite(dark)

    img.convert("RGB").save(path, "PNG", optimize=True)


# ---------------------------------------------------------------- primitives
def add_pic_bg(slide, path):
    pres = slide.part.package.presentation_part.presentation
    pic = slide.shapes.add_picture(path, 0, 0, width=pres.slide_width, height=pres.slide_height)
    pic.name = "bg"
    sp = pic._element
    sp.getparent().remove(sp)
    slide.shapes._spTree.insert(2, sp)
    return pic


def no_line(shape):
    shape.line.fill.background()


def style_run(r, size, color, bold=False, font=FONT, spacing=None):
    f = r.font
    f.name = font
    f.size = Pt(size)
    f.bold = bold
    f.color.rgb = rgb(color)
    # 中文字形同样落到指定字体
    rPr = f._rPr
    ea = rPr.find("{http://schemas.openxmlformats.org/drawingml/2006/main}ea")
    if ea is None:
        ea = etree.SubElement(rPr, "{http://schemas.openxmlformats.org/drawingml/2006/main}ea")
    ea.set("typeface", font)
    cs = rPr.find("{http://schemas.openxmlformats.org/drawingml/2006/main}cs")
    if cs is None:
        cs = etree.SubElement(rPr, "{http://schemas.openxmlformats.org/drawingml/2006/main}cs")
    cs.set("typeface", font)
    if spacing is not None:
        rPr.set("spc", str(int(spacing)))


def textbox(slide, x, y, w, h, lines, size=14, color=TEXT, bold=False,
            align=PP_ALIGN.LEFT, anchor=MSO_ANCHOR.TOP, spacing=None,
            line_spacing=1.2, margins=(0, 0, 0, 0)):
    """lines: str 或 [(text, size, color, bold), ...] 或 str 列表"""
    tb = slide.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(h))
    tf = tb.text_frame
    tf.word_wrap = True
    tf.vertical_anchor = anchor
    tf.margin_left, tf.margin_right, tf.margin_top, tf.margin_bottom = [Inches(m) for m in margins]
    if isinstance(lines, str):
        lines = [lines]
    first = True
    for ln in lines:
        p = tf.paragraphs[0] if first else tf.add_paragraph()
        first = False
        p.alignment = align
        p.line_spacing = line_spacing
        runs = list(ln) if isinstance(ln, list) else [ln]
        for item in runs:
            if isinstance(item, tuple):
                text, sz, col, bd = item
            else:
                text, sz, col, bd = item, size, color, bold
            r = p.add_run()
            r.text = text
            style_run(r, sz, col, bd, spacing=spacing)
    return tb


def rect(slide, x, y, w, h, fill=None, line=None, shape=MSO_SHAPE.RECTANGLE, lw=1.0, radius=None):
    s = slide.shapes.add_shape(shape, Inches(x), Inches(y), Inches(w), Inches(h))
    s.shadow.inherit = False
    if fill:
        s.fill.solid()
        s.fill.fore_color.rgb = rgb(fill)
    else:
        s.fill.background()
    if line:
        s.line.color.rgb = rgb(line)
        s.line.width = Pt(lw)
    else:
        no_line(s)
    if radius is not None and shape == MSO_SHAPE.ROUNDED_RECTANGLE:
        s.adjustments[0] = radius
    s.text_frame.word_wrap = True
    return s


NS = "{http://schemas.openxmlformats.org/drawingml/2006/main}"


def set_cell_borders(cell, spec):
    """spec: {"B": ("16233A", 0.75), "L": None, ...}；None 表示无框"""
    tcPr = cell._tc.get_or_add_tcPr()
    for side in ("L", "R", "T", "B"):
        old = tcPr.find(NS + "ln" + side)
        if old is not None:
            tcPr.remove(old)
    for i, side in enumerate(("L", "R", "T", "B")):
        ln = etree.Element(NS + "ln" + side)
        val = spec.get(side)
        if val is None:
            ln.set("w", "0")
            etree.SubElement(ln, NS + "noFill")
        else:
            color, width_pt = val
            ln.set("w", str(int(width_pt * 12700)))
            ln.set("cap", "flat")
            ln.set("cmpd", "sng")
            ln.set("algn", "ctr")
            solid = etree.SubElement(ln, NS + "solidFill")
            clr = etree.SubElement(solid, NS + "srgbClr")
            clr.set("val", color)
        tcPr.insert(i, ln)


def set_cell(cell, text, size, color, bold=False, align=None, font=FONT,
             line_spacing=1.05, top=0.06, bottom=0.06):
    cell.margin_left = Inches(0.10)
    cell.margin_right = Inches(0.10)
    cell.margin_top = Inches(top)
    cell.margin_bottom = Inches(bottom)
    cell.vertical_anchor = MSO_ANCHOR.MIDDLE
    tf = cell.text_frame
    tf.word_wrap = True
    p = tf.paragraphs[0]
    if align is not None:
        p.alignment = align
    p.line_spacing = line_spacing
    for r in list(p.runs):
        r._r.getparent().remove(r._r)
    r = p.add_run()
    r.text = text
    style_run(r, size, color, bold, font)


# ---------------------------------------------------------------- slides
def clear_placeholder(slide, ph):
    ph._element.getparent().remove(ph._element)


def set_title(slide, text, kicker=None, max_w=11.2):
    ph = slide.shapes.title
    ph.left, ph.top = Inches(0.92), Inches(0.62)
    ph.width, ph.height = Inches(max_w), Inches(0.72)
    tf = ph.text_frame
    tf.word_wrap = True
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = 0
    tf.vertical_anchor = MSO_ANCHOR.MIDDLE
    tf.autofit = None
    p = tf.paragraphs[0]
    p.alignment = PP_ALIGN.LEFT
    p.line_spacing = 1.0
    for r in list(p.runs):
        r._r.getparent().remove(r._r)
    r = p.add_run()
    r.text = text
    style_run(r, 27, TEXT, True)

    rect(slide, 0.60, 0.66, 0.085, 0.62, fill=CYAN)
    if kicker:
        textbox(slide, 0.92, 0.30, 8.0, 0.26, kicker, size=8.5, color=CYAN,
                bold=True, spacing=260)
    # 标题下导引线：左侧亮段 + 全宽暗线
    rect(slide, 0.92, 1.44, 1.5, 0.028, fill=CYAN)
    rect(slide, 2.42, 1.44, 9.4, 0.028, fill=LINE)


def add_footer(slide, idx, total):
    rect(slide, 0.60, 6.94, 12.1, 0.012, fill="16233A")
    rect(slide, 0.60, 6.93, 0.55, 0.028, fill=CYAN)
    textbox(slide, 0.60, 7.00, 6.0, 0.24,
            "优小智 · 校园智能客服与知识库系统", size=8, color=DIM)
    textbox(slide, 8.60, 7.00, 4.1, 0.24,
            [[("WEEK 02   ·   ", 8, DIM, False), ("%02d" % idx, 9.5, CYAN, True),
              (" / %02d" % total, 8.5, DIM, False)]],
            align=PP_ALIGN.RIGHT)


def _text_w(text, size):
    em = size / 72.0
    w = 0.0
    for ch in text:
        w += em * (1.0 if ord(ch) > 0x2E80 else 0.55)
    return w


def fit_rows(tbl, font_size, header_size, col_w, max_h=None):
    import math
    n = len(tbl.rows)
    min_h = min(0.62, max(0.40, (max_h or 4.55) / n))
    for ri, row in enumerate(tbl.rows):
        size = header_size if ri == 0 else font_size
        lines = 1
        for ci, cell in enumerate(row.cells):
            avail = col_w[ci] - 0.22
            txt = cell.text_frame.text
            need = max(_text_w(seg, size) for seg in (txt.split("\n") or [txt]))
            lines = max(lines, math.ceil(need / max(avail, 0.4)))
        row.height = Inches(max(min_h, lines * size * 1.42 / 72 + 0.17))


def style_table(slide, table_shape, top=1.78, width=11.9, left=0.66,
                font_size=13, header_size=13, col_align=None, max_h=None):
    tbl = table_shape.table
    shape = table_shape
    shape.left, shape.top = Inches(left), Inches(top)
    shape.width = Inches(width)
    # 等比缩放列宽
    old = [c.width for c in tbl.columns]
    tot = sum(old)
    for i, c in enumerate(tbl.columns):
        c.width = Emu(int(Inches(width) * old[i] / tot))

    for ri, row in enumerate(tbl.rows):
        for ci, cell in enumerate(row.cells):
            header = ri == 0
            bg = PANEL_HI if header else (PANEL if ri % 2 == 0 else "0A1220")
            cell.fill.solid()
            cell.fill.fore_color.rgb = rgb(bg)
            txt = "\n".join(p.text for p in cell.text_frame.paragraphs)
            # 保留 pandoc 推导出的对齐，首列强制左对齐
            src_align = cell.text_frame.paragraphs[0].alignment
            align = PP_ALIGN.LEFT if ci == 0 else (col_align or src_align or PP_ALIGN.LEFT)
            set_cell(cell, txt, header_size if header else font_size,
                     CYAN if header else ("C9D8EA" if ci else TEXT),
                     bold=header or ci == 0, align=align)
            if header:
                set_cell_borders(cell, {"B": ("2A4A63", 1.0)})
            elif ri == 1:
                set_cell_borders(cell, {"T": ("24405C", 1.0),
                                        "B": ("16233A", 0.75)})
            else:
                set_cell_borders(cell, {"B": ("16233A", 0.75)})
    fit_rows(tbl, font_size, header_size,
             [c.width / 914400.0 for c in tbl.columns], max_h=max_h)
    return table_height(tbl)


def table_height(tbl):
    return sum(r.height for r in tbl.rows) / 914400.0


def callout(slide, text, top):
    h = 0.62
    card = rect(slide, 0.66, top, 11.9, h, fill="0F1B2E", line="1D3350", lw=0.75)
    rect(slide, 0.66, top, 0.055, h, fill=CYAN)
    # 装饰引号
    textbox(slide, 0.86, top + 0.02, 0.55, 0.55, "“", size=30, color="1F4F66", bold=True)
    textbox(slide, 1.38, top, 10.9, h, text, size=12, color="C7D6E9",
            anchor=MSO_ANCHOR.MIDDLE, line_spacing=1.35)
    return top + h


def style_body_bullets(slide, ph, top, size=13.5, bullet_color=CYAN):
    """普通项目符号段落 → 统一的点 + 文本（不使用太重的默认段落缩进）"""
    left, width = 0.66, 11.9
    ph.left, ph.top, ph.width = Inches(left), Inches(top), Inches(width)
    ph.height = Inches(4.9 - top)
    tf = ph.text_frame
    tf.word_wrap = True
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = 0
    tf.vertical_anchor = MSO_ANCHOR.TOP
    for p in tf.paragraphs:
        p.line_spacing = 1.45
        p.space_before = Pt(3)
        # 去自动编号，改用自绘小方块
        pPr = p._pPr if p._pPr is not None else p._p.get_or_add_pPr()
        for tag in ("buChar", "buAutoNum", "buNone", "buBlip"):
            for el in pPr.findall("{http://schemas.openxmlformats.org/drawingml/2006/main}" + tag):
                pPr.remove(el)
        indent_marker(p, pPr)
        for r in p.runs:
            style_run(r, size, "D5E2F2", r.font.bold)


def indent_marker(p, pPr):
    ns = "{http://schemas.openxmlformats.org/drawingml/2006/main}"
    pPr.set("marL", str(int(Inches(0.30))))
    pPr.set("indent", str(int(-Inches(0.30))))
    bu_clr = etree.SubElement(pPr, ns + "buClr")
    c = etree.SubElement(bu_clr, ns + "srgbClr")
    c.set("val", CYAN)
    bu = etree.SubElement(pPr, ns + "buChar")
    bu.set("char", "▪")
    for child in list(pPr):
        pass


def parse_groups(tf):
    """按加粗标题段落切分『产出 / 待确认』这类两段式内容"""
    groups = []
    cur = None
    for p in tf.paragraphs:
        txt = p.text.strip()
        if not txt:
            continue
        bold = bool(p.runs) and all(r.font.bold for r in p.runs if r.text.strip())
        short = len(txt) <= 14
        if bold and short and (cur is None or cur["items"]):
            cur = {"title": txt, "items": []}
            groups.append(cur)
        elif cur is None:
            cur = {"title": "", "items": []}
            groups.append(cur)
            cur["items"].append(txt)
        else:
            cur["items"].append(txt)
    return groups


def style_cards(slide, ph, top=2.00):
    groups = parse_groups(ph.text_frame)
    clear_placeholder(slide, ph)
    n = max(1, len(groups))
    gap = 0.30
    card_w = (11.9 - gap * (n - 1)) / n
    for i, g in enumerate(groups):
        x = 0.66 + i * (card_w + gap)
        rect(slide, x, top, card_w, 3.55, fill="0E1829", line="1E3350", lw=0.75)
        rect(slide, x, top, card_w, 0.045, fill=CYAN if i == 0 else INDIGO)
        textbox(slide, x + 0.36, top + 0.24, card_w - 0.7, 0.4,
                g["title"] or "要点", size=15, color=TEXT, bold=True)
        rect(slide, x + 0.36, top + 0.70, 0.55, 0.03, fill=CYAN if i == 0 else INDIGO)
        body = []
        for it in g["items"]:
            body.append([("▪  ", 11, CYAN if i == 0 else INDIGO, True),
                         (it, 13, "C9D8E9", False)])
        textbox(slide, x + 0.36, top + 1.02, card_w - 0.72, 3.5 - 0.95,
                body, size=13, color="C9D8E9", line_spacing=1.95)


def process(src, dst, workdir):
    prs = Presentation(src)
    prs.slide_width = Inches(SW)
    prs.slide_height = Inches(SH)
    total = len(prs.slides)
    bg_content = os.path.join(workdir, "bg-content.png")
    bg_hero = os.path.join(workdir, "bg-hero.png")
    make_bg(bg_content, hero=False)
    make_bg(bg_hero, hero=True)

    kickers = KICKERS

    for i, slide in enumerate(prs.slides, start=1):
        title_ph = slide.shapes.title
        title_text = title_ph.text_frame.text.strip()

        if i == 1:
            body = [s for s in slide.shapes if s.is_placeholder and s != title_ph and s.has_text_frame]
            lines = [p.text.strip() for p in body[0].text_frame.paragraphs if p.text.strip()] if body else []
            add_pic_bg(slide, bg_hero)
            for shp in list(slide.shapes):
                if shp.is_placeholder:
                    clear_placeholder(slide, shp)
            rect(slide, 0, 0, 0.16, SH, fill=CYAN)
            rect(slide, 1.15, 1.62, 0.9, 0.05, fill=CYAN)
            textbox(slide, 1.15, 1.86, 9.0, 0.3, "PROJECT 02  ·  WEEK 02  ·  2026.12.15",
                    size=10, color=CYAN, bold=True, spacing=320)
            hero_title = re.sub(r"^第\s*2\s*周\s*[·・]\s*", "", title_text)
            textbox(slide, 1.12, 2.30, 10.6, 1.5, hero_title, size=46,
                    color=TEXT, bold=True, line_spacing=1.05)
            textbox(slide, 1.16, 3.52, 9.4, 0.5, "优小智 · 校园智能客服与知识库系统",
                    size=20, color="9FB6D1", bold=False)
            rect(slide, 1.16, 4.20, 1.35, 0.05, fill=CYAN)
            rect(slide, 2.51, 4.20, 7.9, 0.05, fill=LINE)
            meta = [l for l in lines[2:]]  # 汇报 / 日期
            meta = [re.sub(r"\s*／\s*", "   /   ", m) for m in meta]
            textbox(slide, 1.16, 4.55, 9.6, 1.0, meta, size=11, color=MUTED, line_spacing=1.6)
            textbox(slide, 1.16, 6.72, 6.4, 0.3, "BACKEND  ·  REST API  ·  TESTING",
                    size=8, color=DIM, spacing=200)
            textbox(slide, 10.4, 6.72, 2.3, 0.3, "01 / %02d" % total, size=8.5,
                    color=CYAN, bold=True, align=PP_ALIGN.RIGHT)
            continue

        # pandoc 内联图：先定位，再铺背景（保证背景在最底层）
        for pic in [s for s in slide.shapes if s.shape_type == 13 and s.name != "bg"]:
            max_w, max_h = Inches(9.8), Inches(5.0)
            scale = min(max_w / pic.width, max_h / pic.height)
            pic.width = int(pic.width * scale)
            pic.height = int(pic.height * scale)
            w = pic.width
            pic.left = int((Inches(SW) - w) / 2)
            pic.top = int(Inches(1.72) + max(0, (Inches(5.05) - pic.height)) / 2)

        add_pic_bg(slide, bg_content)
        if i != total:
            add_footer(slide, i, total)

        if i == total:
            add_pic_bg(slide, bg_hero)
            rect(slide, 0, 0, 0.16, SH, fill=CYAN)
            body = [s for s in slide.shapes if s.is_placeholder and s != title_ph and s.has_text_frame]
            lines = [p.text.strip() for p in body[0].text_frame.paragraphs if p.text.strip()] if body else []
            for shp in list(slide.shapes):
                if shp.is_placeholder:
                    clear_placeholder(slide, shp)
            rect(slide, 1.15, 1.80, 0.9, 0.05, fill=CYAN)
            textbox(slide, 1.15, 2.04, 9.0, 0.3, "THANK YOU  ·  Q & A", size=10,
                    color=CYAN, bold=True, spacing=320)
            textbox(slide, 1.12, 2.48, 10.6, 1.1, title_text, size=44, color=TEXT,
                    bold=True)
            textbox(slide, 1.16, 3.72, 9.6, 1.6, lines, size=12.5, color="A9BCD4",
                    line_spacing=1.75)
            rect(slide, 1.16, 5.55, 1.35, 0.05, fill=CYAN)
            rect(slide, 2.51, 5.55, 7.9, 0.05, fill=LINE)
            textbox(slide, 10.4, 6.72, 2.3, 0.3, "%02d / %02d" % (i, total), size=8.5,
                    color=CYAN, bold=True, align=PP_ALIGN.RIGHT)
            continue

        set_title(slide, title_text, kickers[i - 1] if i - 1 < len(kickers) else None)

        table_shapes = [s for s in slide.shapes if getattr(s, "has_table", False)]
        body_phs = [s for s in slide.shapes if s.is_placeholder and s != title_ph and s.has_text_frame]

        if table_shapes:
            tbl_shape = table_shapes[0]
            tbl = tbl_shape.table
            nrows = len(tbl.rows)
            font_size = 13 if nrows <= 6 else (12 if nrows <= 8 else 11)
            groups = [(ph, ph.text_frame.text.strip()) for ph in body_phs
                      if ph.text_frame.text.strip()]
            h = style_table(slide, tbl_shape, top=1.78, width=11.9, left=0.66,
                            font_size=font_size, header_size=font_size,
                            max_h=3.80 if groups else None)
            for ph, txt in groups:
                clear_placeholder(slide, ph)
            if groups:
                callout(slide, groups[0][1], top=6.02)
        elif body_phs:
            ph = body_phs[0]
            tgs = parse_groups(ph.text_frame)
            if len(tgs) >= 2 and all(g["title"] for g in tgs):
                style_cards(slide, ph, top=2.00)
            else:
                style_body_bullets(slide, ph, top=1.86)

    prs.save(dst)


if __name__ == "__main__":
    src, dst = sys.argv[1], sys.argv[2]
    with tempfile.TemporaryDirectory(dir="/tmp/opencode") as td:
        process(src, dst, td)
