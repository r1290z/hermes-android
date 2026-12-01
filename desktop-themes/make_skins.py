"""Generate Hermes skins from the Android app's palettes.

A skin is the seam every surface shares: `~/.hermes/skins/<name>.yaml` is read by
`hermes_cli/skin_engine.py` and pushed to the TUI, the desktop window and the
gateway over JSON-RPC. That is why the port lives here and not in
`dashboard-themes/*.yaml` — those only reach the older dashboard bootstrap, and a
half-applied palette is worse than none.

Android keeps two independent layers — PALETTE (colours) and LOOK (corner radius,
hairline outline, monospaced labels). A skin carries both: `colors` is the palette,
`customCSS` is the look. So the six files below are palette × look, generated from
one table so the phone and the desktop cannot drift apart.

Run: python3 make_desktop_themes.py
Writes: ~/.hermes/skins/hermes-*.yaml
"""

from __future__ import annotations

import pathlib

OUT = pathlib.Path.home() / ".hermes" / "skins"

# Copied verbatim from app/src/main/res/values/themes.xml (Theme.Hermes.Palette.*).
PALETTES = {
    "ristretto": {
        "label": "Ristretto",
        "bg": "#211b1b",
        "card": "#2c2525",
        "text": "#e6d9db",
        "text2": "#a49696",
        "line": "#3d2f2a",
        "accent": "#f38d70",
        "code": "#181414",
        "ok": "#6fcf97",
        "warn": "#f5b94c",
        "error": "#e25563",
    },
    "tokyo": {
        "label": "Tokyo Night",
        "bg": "#1a1b26",
        "card": "#1f2335",
        "text": "#c0caf5",
        "text2": "#787c99",
        "line": "#2a2f45",
        "accent": "#7aa2f7",
        "code": "#13131a",
        "ok": "#9ece6a",
        "warn": "#e0af68",
        "error": "#f7768e",
    },
    "latte": {
        "label": "Catppuccin Latte",
        "bg": "#e6e9ef",
        "card": "#ffffff",
        "text": "#4c4f69",
        "text2": "#6c6f85",
        "line": "#dce0e8",
        "accent": "#1e66f5",
        "code": "#eff1f5",
        "ok": "#40a02b",
        "warn": "#df8e1d",
        "error": "#d20f39",
    },
}

MONO = 'ui-monospace, "SF Mono", "Cascadia Mono", Menlo, Consolas, monospace'


def ricing_css(p: dict) -> str:
    """The ricing signature, as CSS on top of the skin's own palette.

    Two things only, both chosen because they are what actually makes Oma read as a
    HUD: a hairline on every surface, and console-like labels. Body copy stays in the
    sans face — a fully monospaced UI is harder to read, not more styled.

    `--ui-stroke-*` feeds the `border-border` utilities, so one override outlines
    every card at once. The composer and starter tiles carry hard-coded radii
    (20px / 12px), which is why they are named explicitly — `--radius-scalar` alone
    would leave the two most visible surfaces round.
    """
    return f""":root {{
  --ui-stroke-tertiary: {p['line']};
  --ui-stroke-secondary: {p['line']};
  --ui-stroke-primary: {p['line']};
  --radius-scalar: .18;
}}
/* Sharp corners on the surfaces that hard-code their radius. */
[data-slot="composer-surface"],
[data-slot="composer-root"],
[data-slot="composer-bounds"],
[data-slot="dialog-content"],
.hm-starter {{
  /* 3px, not 6px: the clean variant already renders these surfaces at 4.8px, so a
     "sharper" 6px would have been rounder than the theme it is meant to sharpen. */
  border-radius: 3px !important;
}}
/* Labels read as a console. */
.text-xs,
.text-\\[10px\\],
.text-\\[11px\\],
.uppercase,
time {{
  font-family: {MONO};
  letter-spacing: 0.03em;
  text-transform: lowercase;
}}
"""


def skin_yaml(key: str, p: dict, ricing: bool) -> str:
    name = f"hermes-{key}" + ("-omarchy" if ricing else "")
    what = (
        "рисование Omarchy: резкие углы, обводка, моноширинные подписи"
        if ricing
        else "палитра приложения, мягкие скругления"
    )
    # ui_text drives the desktop's foreground seed; ui_accent the accent; ui_border
    # the hairline; the banner_*/status_bar_* keys keep the TUI in the same family
    # instead of inheriting the default skin's gold.
    colors = {
        "background": p["bg"],
        "ui_text": p["text"],
        "ui_border": p["line"],
        "ui_accent": p["accent"],
        "ui_label": p["accent"],
        "ui_ok": p["ok"],
        "ui_warn": p["warn"],
        "ui_error": p["error"],
        "banner_border": p["line"],
        "banner_title": p["accent"],
        "banner_accent": p["accent"],
        "banner_dim": p["text2"],
        "banner_text": p["text"],
        "status_bar_bg": p["code"],
        "status_bar_text": p["text"],
        "status_bar_strong": p["accent"],
        "status_bar_dim": p["text2"],
        "status_bar_good": p["ok"],
        "status_bar_warn": p["warn"],
        "status_bar_bad": p["warn"],
        "status_bar_critical": p["error"],
        "session_label": p["accent"],
        "session_border": p["line"],
        "completion_menu_bg": p["card"],
        "completion_menu_current_bg": p["line"],
        "selection_bg": p["line"],
        "input_rule": p["line"],
        "prompt": p["accent"],
        "response_border": p["line"],
    }

    lines = [
        "# Generated from the Android app's palettes (hermes-app/Theme.kt).",
        f"# {p['label']} — {what}.",
        f"name: {name}",
        f'description: "Стиль Hermes с телефона: {p["label"]}, {what}"',
        "colors:",
    ]
    lines += [f'  {k}: "{v}"' for k, v in colors.items()]
    if ricing:
        lines += ["customCSS: |", *[f"  {ln}" for ln in ricing_css(p).rstrip().splitlines()]]
    return "\n".join(lines) + "\n"


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    written = []
    for key, palette in PALETTES.items():
        for ricing in (False, True):
            name = f"hermes-{key}" + ("-omarchy" if ricing else "")
            (OUT / f"{name}.yaml").write_text(skin_yaml(key, palette, ricing), encoding="utf-8")
            written.append(name)
    print(f"записано в {OUT}:")
    for w in written:
        print("  ", w)


if __name__ == "__main__":
    main()
