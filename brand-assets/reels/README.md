# LUPIN. reels — video brand profile

Brand profile for the IT Reelsmaker Claude Code plugin (vertical Reels / TikTok editing).

- `brands/lupin/` — `brand.json` (colors, fonts, logos, tone `story`), `rules.md` (from `../campaign/THE-HEIST.md` and `../social/SOCIAL-KIT.md`), `cta.md`, `assets/` (logo light/dark, L mark light/dark, keyed from `../LUPIN — Cap Logo@2x.png`).
- `reel-defaults.json` — project defaults (default brand: lupin).
- `brand-test-stills.png` — test render of a hook and a CTA scene.

## Using it in a cloud session

The editing project lives outside the repo, in `/home/user/reels` (the cloud environment's setup script installs
Whisper, OpenCV, rembg, the face model and Arabic fonts). In a fresh session:

1. `kit.py new reels` inside `/home/user/reels`, then `npm install` in `/home/user/reels/reels`.
2. Copy `brands/` and `reel-defaults.json` from here into `/home/user/reels/`, then `brand.py export lupin --remotion reels`.
3. In `reels/remotion.config.ts`, render with the pre-installed Chromium:
   `Config.setBrowserExecutable("/opt/pw-browsers/chromium-1243/chrome-linux64/chrome")`.
   Remotion's own browser download host is blocked, and chrome-headless-shell does not trust the proxy certificate
   when the page loads Google Fonts.

## Known issues (to fix on the first real video)

- Arabic text in the kit's scenes is left-aligned and the final "." lands on the wrong side: Arabic needs right-aligned (RTL) layout.
- The kit fills the hook's accent word with the accent color (gold). The brand book says gold is a detail, never a fill:
  use the beige marker (#D8C8B0) for word highlights instead.
