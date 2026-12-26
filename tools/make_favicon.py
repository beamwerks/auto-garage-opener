"""Draws package/favicon.png: a garage with its door half open over a car. Run once; the PNG is checked in."""
from pathlib import Path
from PIL import Image, ImageDraw

S = 4 * 256  # draw big, scale down for smooth edges
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
k = S / 256

def r(*v):
    return [round(x * k) for x in v]

d.rounded_rectangle(r(8, 8, 248, 248), radius=round(44 * k), fill=(30, 136, 229, 255))
white = (255, 255, 255, 255)
blue = (30, 136, 229, 255)
# garage: roof and walls
d.polygon(r(128, 40, 220, 96, 220, 212, 36, 212, 36, 96), fill=white)
# door opening
d.rectangle(r(62, 112, 194, 212), fill=blue)
# door, half up, three panels
for y in (112, 130, 148):
    d.rectangle(r(62, y, 194, y + 14), fill=white)
# car in the opening
d.rounded_rectangle(r(78, 176, 178, 204), radius=round(8 * k), fill=white)
d.polygon(r(94, 178, 106, 160, 150, 160, 162, 178), fill=white)
d.ellipse(r(88, 196, 108, 216), fill=blue)
d.ellipse(r(148, 196, 168, 216), fill=blue)
d.ellipse(r(93, 201, 103, 211), fill=white)
d.ellipse(r(153, 201, 163, 211), fill=white)
out = Path(__file__).resolve().parent.parent / "package" / "favicon.png"
img.resize((256, 256), Image.LANCZOS).save(out, optimize=True)
print(out, out.stat().st_size)
