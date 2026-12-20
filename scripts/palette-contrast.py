#!/usr/bin/env python3
"""WCAG 2.x contrast ratios for the proposed Iteration 11 Minimal Pro palettes (docs/developer/iteration-11-design.md).

Same maths as `Contrast.ratio` in ui/theme/Tokens.kt. Theme.kt derives `borderStrong` as
lerp(hairline, textMuted, 0.55) (Compose's Color lerp interpolates in Oklab, so this does too); the proposal sets it
explicitly because the derived value misses 3:1 on raised surfaces. Both are printed.
Run: python3 scripts/palette-contrast.py   (prints a Markdown table; FAIL marks a pair under its target)
"""

DARK = dict(
    rail="#0C1318", sidebar="#0F171D", content="#11191F", card="#19242C", cardHigh="#1F2B34", elevated="#25333D",
    hairline="#293740", borderStrong="#6E7E88", text="#DCE4E9", textDim="#A6B4BD", textMuted="#8C9BA5",
    accent="#29B3B5", accentDeep="#0E3B3E", onAccent="#03201F",
    online="#43C07A", offline="#5B6B75", danger="#F2716F", warning="#F0B85A",
)
LIGHT = dict(
    rail="#E5EAED", sidebar="#EDF1F3", content="#F6F8F9", card="#FFFFFF", cardHigh="#F1F4F6", elevated="#E8EDF0",
    hairline="#D3DCE1", borderStrong="#7A8790", text="#11191F", textDim="#42515B", textMuted="#53636D",
    accent="#0A7173", accentDeep="#CDEDEE", onAccent="#FFFFFF",
    online="#237A48", offline="#7C8A92", danger="#BE3D3D", warning="#8F5F0C",
)
# The ticket's starting accent, checked on its own so the light-theme change is explained by numbers.
TICKET_ACCENT = "#29B3B5"


def rgb(h):
    h = h.lstrip("#")
    return [int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)]


def to_lin(c):
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def from_lin(c):
    return 12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055


def lum(h):
    r, g, b = (to_lin(c) for c in rgb(h))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def ratio(a, b):
    la, lb = lum(a), lum(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def oklab(h):
    r, g, b = (to_lin(c) for c in rgb(h))
    l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1 / 3)
    m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1 / 3)
    s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1 / 3)
    return (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)


def from_oklab(L, A, B):
    l = (L + 0.3963377774 * A + 0.2158037573 * B) ** 3
    m = (L - 0.1055613458 * A - 0.0638541728 * B) ** 3
    s = (L - 0.0894841775 * A - 1.2914855480 * B) ** 3
    r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
    g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
    b = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
    return "#" + "".join(f"{round(min(1, max(0, from_lin(c))) * 255):02X}" for c in (r, g, b))


def lerp(a, b, t):
    x, y = oklab(a), oklab(b)
    return from_oklab(*(p + (q - p) * t for p, q in zip(x, y)))


SURFACES = ["rail", "sidebar", "content", "card", "cardHigh", "elevated"]
PAGE = ["content", "card", "cardHigh", "elevated"]  # elevated: the proposal puts sheets and menus there


def checks(p):
    p = dict(p, derivedBorderStrong=lerp(p["hairline"], p["textMuted"], 0.55))
    rows = []
    for fg in ("text", "textDim"):
        for bg in SURFACES:
            rows.append((fg, bg, 4.5, "body text"))
    for fg in ("textMuted", "accent", "danger", "warning", "online"):
        for bg in PAGE:
            rows.append((fg, bg, 4.5, "body text"))
    rows += [("onAccent", "accent", 4.5, "button label"), ("text", "accentDeep", 4.5, "selected segment"),
             ("accent", "accentDeep", 4.5, "selected item label")]
    for bg in PAGE:
        rows.append(("borderStrong", bg, 3.0, "control outline (non-text)"))
        rows.append(("derivedBorderStrong", bg, 3.0, "today's derived outline, for comparison"))
        rows.append(("accent", bg, 3.0, "focus ring / active icon (non-text)"))
    for bg in ("content", "card"):
        rows.append(("hairline", bg, 3.0, "divider (decorative, see note)"))
    rows.append(("offline", "content", 3.0, "status dot (non-text, with label)"))
    return p, [(fg, bg, target, use, ratio(p[fg], p[bg])) for fg, bg, target, use in rows]


def main():
    for name, pal in (("Minimal Pro dark", DARK), ("Minimal Pro light", LIGHT)):
        p, rows = checks(pal)
        print(f"\n### {name}\n")
        print("| Foreground | Background | Ratio | Target | Use | Result |\n|---|---|---|---|---|---|")
        for fg, bg, target, use, r in rows:
            print(f"| {fg} `{p[fg]}` | {bg} `{p[bg]}` | {r:.2f} | {target}:1 | {use} | {'pass' if r >= target else 'FAIL'} |")
    print("\n### Ticket starting accent #29B3B5\n")
    for label, bg in (("dark content #11191F", "#11191F"), ("dark card #19242C", "#19242C"),
                      ("light card #FFFFFF", "#FFFFFF"), ("light content #F6F8F9", "#F6F8F9")):
        print(f"- on {label}: {ratio(TICKET_ACCENT, bg):.2f}")
    print(f"- white text on #29B3B5: {ratio('#FFFFFF', TICKET_ACCENT):.2f}; #03201F on #29B3B5: {ratio('#03201F', TICKET_ACCENT):.2f}")


if __name__ == "__main__":
    main()
