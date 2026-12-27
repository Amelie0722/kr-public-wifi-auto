#!/usr/bin/env python3
"""
Reference asset pipeline for KRWiFi Phase 2A industrial-metal subway stage (9 drawable-nodpi WebPs).
Requires Pillow + NumPy when regenerating from 5 master PNGs.
"""
# Parameters locked in Phase 2A industrial-metal remaster:
# - Stage resolution: 1080x1920 (ARGB_8888 decoded in app, zero RGB_565 banding)
# - Opening rect (756x1344 master): x=139..616, y=409..1085 -> norm(0.1839, 0.3043, 0.8148, 0.8073)
# - Header lintel accent: norm(0.1614, 0.2932, 0.8386, 0.2984)
# - Opposite-wall backlit signboard: norm(0.2937, 0.4635, 0.7063, 0.5156)
# - Sprite train: 2016x620 RGBA WebP (q=92, exact=True), neutral stripe y=0.688..0.777
print("KRWiFi Phase 2A industrial-metal subway assets are pre-baked in app/src/main/res/drawable-nodpi/.")
