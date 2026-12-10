"""Stitches the three recorded runs (tools/gif/frames/*) into docs/media/netcode-150ms.gif."""
from pathlib import Path
from PIL import Image

HERE = Path(__file__).parent
RUNS = ["anaive", "bpredicted", "cinterpolated"]  # folder names (the receiver strips "_")
OUT = HERE.parent.parent / "docs" / "media" / "netcode-150ms.gif"

count = min(len(list((HERE / "frames" / r).glob("*.png"))) for r in RUNS)
frames = []
for n in range(count):
    panels = [Image.open(HERE / "frames" / r / f"{n:04d}.png").convert("RGB") for r in RUNS]
    out = Image.new("RGB", (sum(p.width for p in panels) + 4 * (len(panels) - 1), panels[0].height), (40, 44, 52))
    x = 0
    for p in panels:
        out.paste(p, (x, 0))
        x += p.width + 4
    frames.append(out)

# One shared palette: the scene has few colours, so the file stays small and colours stay stable.
palette = frames[len(frames) // 2].quantize(colors=64, method=Image.Quantize.MEDIANCUT)
q = [f.quantize(palette=palette, dither=Image.Dither.NONE) for f in frames]
OUT.parent.mkdir(parents=True, exist_ok=True)
q[0].save(OUT, save_all=True, append_images=q[1:], duration=50, loop=0, optimize=True, disposal=1)
print(f"{OUT} ({OUT.stat().st_size // 1024} KB, {count} frames)")
