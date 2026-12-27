# Android Liquid Glass TabBar (`OpenGL ES 3.0` — 1:1 Port)

A self-contained, drop-in **Kotlin + OpenGL ES 3.0** port of `liquid-glass/core/` and `liquid-glass/tabbar/`.

Every shader, spring, color matrix, SDF formula, 9-tap separable binomial mip pyramid, 5-tap spectral dispersion, 4-lobe specular highlight, and `96×96` `GlowCoverage` LUT is ported 1:1 from the WebGL2 version.

---

## Structure

```text
android-tabbar/
├── build.gradle.kts
├── src/main/
│   ├── AndroidManifest.xml
│   ├── assets/                        # Copy liquid-glass/image.png here as image.png
│   └── java/com/glassiphy/tabbar/
│       ├── MainActivity.kt            # Ready-to-run demo Activity (Backdrop & Glass toggles)
│       ├── core/
│       │   ├── math/
│       │   │   ├── Spring.kt          # Spring + ScalarSpring (exact analytic oscillator)
│       │   │   ├── VelocityIntegrator.kt
│       │   │   └── FlexController.kt  # FlexInteraction + FlexAnimation + glow/tails
│       │   ├── glass/
│       │   │   ├── MaterialProvider.kt # regular, clear, control, slider, adaptive color
│       │   │   └── RenderParams.kt     # yccComposite, bg/fg uniform builders
│       │   ├── gl/
│       │   │   ├── GlUtils.kt         # texStorage2D FBOs, binomial mipmaps, Y-flipped uploads
│       │   │   ├── Glow.kt            # 96×96 GlowCoverage LUT + Rec.709 glow matrices
│       │   │   └── WhiteGlass.kt      # Auto-switch: light/white -> whiteGlass; image/dark -> UiUi/IPR
│       │   └── shaders/
│       │       └── Shaders.kt         # Verbatim GLSL ES 3.00 shaders
│       └── tabbar/
│           ├── TabBarConfig.kt        # Editable layout, colors, items, springs, lens, glass
│           ├── TabBarController.kt    # TabBar + LiquidLens (Large) controller
│           ├── TabContentRenderer.kt  # Vector icon + label alpha strip renderer (PathParser)
│           ├── TabBarGLPipeline.kt    # 5-pass GLES 3.0 compositor with caching & scissor
│           └── TabBarView.kt          # Drop-in GLSurfaceView widget
```

## How to Use in Android Studio / Online Android Simulator

1. Copy the `src/main/java/com/glassiphy/tabbar/` package into your Android project's `app/src/main/java/`.
2. Copy `liquid-glass/image.png` into `app/src/main/assets/image.png` (optional — falls back to the teal gradient if omitted).
3. Ensure your `app/build.gradle.kts` includes:
   ```kotlin
   implementation("androidx.core:core-ktx:1.15.0")
   ```
   (Used for `androidx.core.graphics.PathParser` to render the exact SVG icon paths.)
4. Ensure `AndroidManifest.xml` declares:
   ```xml
   <uses-feature android:glEsVersion="0x00030000" android:required="true" />
   ```
5. Run `MainActivity` (or drop `TabBarView` directly into any layout).

## Differences Handled for OpenGL ES 3.0
- **No `UNPACK_FLIP_Y_WEBGL`:** `GlUtils.flipBitmapY()` flips uploaded bitmaps vertically so UV `(0, 0)` matches WebGL2 bottom-left origin and shaders stay byte-for-byte identical.
- **Logical points (`dp`):** `TabBarView` divides `MotionEvent` pixels and surface dimensions by `displayMetrics.density` so all geometry (`62 pt` height, `21 pt` margin, `86 pt` cell, `16 pt` lens outset) and spring thresholds match 1:1 across phone densities.
- **Vector icons:** Uses `PathParser.createPathFromPathData()` with the exact SVG paths from `liquid-glass/tabbar/gl/icons.js`.
