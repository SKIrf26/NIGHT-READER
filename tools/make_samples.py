"""Generates small sample books in many formats for the emulator smoke test."""
import io, os, sys, zipfile, base64, subprocess, struct

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
CH1 = ["Chapter One", "The night was quiet and the moon hung low over the hills. Mara opened the old book.",
       "Every page smelled of rain and cedar. She read slowly, savouring each word, until her eyes grew heavy."]
CH2 = ["Chapter Two", "Morning came with birdsong. The book lay open on her chest, still warm from the lamp.",
       "She smiled, marked the page, and promised herself one more chapter tonight."]

# EPUB
def epub(path):
    z = zipfile.ZipFile(path, "w")
    z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
    z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
    z.writestr("OEBPS/content.opf", '''<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Quiet Night (EPUB)</dc:title><dc:creator>Sample Author</dc:creator><dc:identifier id="id">x</dc:identifier></metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/></manifest>
<spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>''')
    z.writestr("OEBPS/nav.xhtml", '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="text/c1.xhtml">Chapter One</a></li><li><a href="text/c2.xhtml">Chapter Two</a></li></ol></nav></body></html>')
    for i, ch in enumerate([CH1, CH2], 1):
        z.writestr(f"OEBPS/text/c{i}.xhtml", f'<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>{ch[0]}</h1>' + "".join(f"<p>{p}</p>" for p in ch[1:]) + "</body></html>")
    z.close()
epub(f"{out}/sample.epub")

# a long book for the page-turning stress test: 4 chapters x 70 paragraphs
def long_epub(path):
    import random
    r = random.Random(3)
    words = "night owl river stone lantern whisper forest morning cold bright quiet garden window letter silver horse dream market winter candle bridge shadow mountain story voice harbor island anchor feather".split()
    z = zipfile.ZipFile(path, "w")
    z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
    z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
    items = "".join(f'<item id="c{i}" href="c{i}.xhtml" media-type="application/xhtml+xml"/>' for i in range(1, 5))
    spine = "".join(f'<itemref idref="c{i}"/>' for i in range(1, 5))
    z.writestr("OEBPS/content.opf", f'<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Long Book (stress)</dc:title><dc:identifier id="id">long</dc:identifier></metadata><manifest>{items}</manifest><spine>{spine}</spine></package>')
    for i in range(1, 5):
        paras = []
        for k in range(70):
            n = r.randint(8, 120)
            sent = " ".join(r.choice(words) for _ in range(n))
            paras.append(f"<p>{sent.capitalize()}. Paragraph {k + 1} ends here.</p>")
        z.writestr(f"OEBPS/c{i}.xhtml", f'<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Part {i}</h1>' + "".join(paras) + "</body></html>")
    z.close()
long_epub(f"{out}/long.epub")

open(f"{out}/sample.txt", "w").write("\n\n".join(CH1 + CH2))
open(f"{out}/sample.md", "w").write(f"# {CH1[0]}\n\n" + "\n\n".join(CH1[1:]) + f"\n\n# {CH2[0]}\n\n" + "\n\n".join(CH2[1:]))
open(f"{out}/sample.html", "w").write("<html><head><title>The Quiet Night (HTML)</title></head><body>" + "".join(f"<h2>{c[0]}</h2>" + "".join(f"<p>{p}</p>" for p in c[1:]) for c in [CH1, CH2]) + "</body></html>")
open(f"{out}/sample.rtf", "w").write(r"{\rtf1\ansi{\fonttbl\f0 Times;}\f0 " + r"\par\par ".join(CH1 + CH2) + "}")
open(f"{out}/sample.fb2", "w").write('<?xml version="1.0" encoding="utf-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><author><first-name>Sample</first-name><last-name>Writer</last-name></author><book-title>The Quiet Night (FB2)</book-title></title-info></description><body>' + "".join(f"<section><title><p>{c[0]}</p></title>" + "".join(f"<p>{p}</p>" for p in c[1:]) + "</section>" for c in [CH1, CH2]) + "</body></FictionBook>")

# DOCX
d = zipfile.ZipFile(f"{out}/sample.docx", "w")
d.writestr("[Content_Types].xml", '<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>')
paras = "".join(
    (f'<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>{c[0]}</w:t></w:r></w:p>' + "".join(f"<w:p><w:r><w:t>{p}</w:t></w:r></w:p>" for p in c[1:]))
    for c in [CH1, CH2])
d.writestr("word/document.xml", f'<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>{paras}</w:body></w:document>')
d.close()

# MOBI (uncompressed PalmDOC + MOBI header)
html = ("<html><body>" + "<mbp:pagebreak/>".join(f"<h1>{c[0]}</h1>" + "".join(f"<p>{p}</p>" for p in c[1:]) for c in [CH1, CH2]) + "</body></html>").encode()
recs = [html[i:i + 4096] for i in range(0, len(html), 4096)]
title = b"The Quiet Night (MOBI)"
mobi_len = 0xE8
r0 = bytearray(16 + mobi_len)
struct.pack_into(">HHIHHHH", r0, 0, 1, 0, len(html), len(recs), 4096, 0, 0)
r0[16:20] = b"MOBI"; struct.pack_into(">I", r0, 20, mobi_len); struct.pack_into(">I", r0, 28, 65001)
struct.pack_into(">II", r0, 84, len(r0), len(title))
r0 += title + b"\0\0"
records = [bytes(r0)] + recs
hdr = bytearray(78); hdr[0:len(title)] = title; hdr[60:68] = b"BOOKMOBI"; struct.pack_into(">H", hdr, 76, len(records))
off = 78 + 8 * len(records) + 2
table = b""
for i, r in enumerate(records):
    table += struct.pack(">IB3s", off, 0, i.to_bytes(3, "big")); off += len(r)
open(f"{out}/sample.mobi", "wb").write(bytes(hdr) + table + b"\0\0" + b"".join(records))

# CBZ (solid colour PNG pages)
import zlib
def png(w, h, rgb):
    raw = b"".join(b"\0" + bytes(rgb) * w for _ in range(h))
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
c = zipfile.ZipFile(f"{out}/sample.cbz", "w")
for i, col in enumerate([(200, 60, 60), (60, 160, 90), (60, 90, 200)], 1):
    c.writestr(f"page{i}.png", png(300, 450, col))
c.close()

# Audio: an audiobook split into 3 mp3 files, zipped
parts = []
for i, freq in enumerate([330, 440, 550], 1):
    p = f"{out}/part{i}.mp3"
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency={freq}:duration=20",
                    "-metadata", "album=Sample Audiobook", "-metadata", "artist=Narrator", "-metadata", f"title=Part {i}", p], check=True)
    parts.append(p)
za = zipfile.ZipFile(f"{out}/audiobook.zip", "w")
for p in parts: za.write(p, os.path.basename(p))
za.close()

# PDF (two pages of text)
try:
    from fpdf import FPDF
    pdf = FPDF(); pdf.set_font("Helvetica", size=12)
    for ch in [CH1, CH2]:
        pdf.add_page(); pdf.multi_cell(0, 8, "\n\n".join(ch))
    pdf.set_title("The Quiet Night (PDF)")
    pdf.output(f"{out}/sample.pdf")
except Exception as e:
    print("no pdf:", e)
print("samples:", sorted(os.listdir(out)))
