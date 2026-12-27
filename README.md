# Android Liquid Glass (`OpenGL ES 3.0` — 1:1 Port)

Self-contained, drop-in **Kotlin + OpenGL ES 3.0** ports of the Liquid Glass WebGL2 components (`tabbar`, `slider`, `switch`, `btn`, `menu`). Every shader, spring, color matrix, SDF formula, 9-tap separable binomial mip pyramid, 5-tap spectral dispersion, 4-lobe specular highlight, `sdfUnion` bridge, and `96×96` `GlowCoverage` LUT is ported 1:1.

---

## Included Components

| Component | View Class | Package | Key Methods / Callbacks |
|---|---|---|---|
| **TabBar** | `TabBarView` | `com.glassiphy.tabbar.tabbar` | `setBackdropBitmap`, `setBackdropMode`, `setGlassVariant`, `setSelectedTab`, `onTabSelected` |
| **Slider** | `SliderView` | `com.glassiphy.tabbar.slider` | `setBackdropBitmap`, `setBackdropMode`, `setStyle("default" \| "thumbless")`, `setValue`, `onValueChanged` |
| **Switch** | `SwitchView` | `com.glassiphy.tabbar.switchcontrol` | `setBackdropBitmap`, `setBackdropMode`, `setOn`, `toggle`, `setPreviewScale`, `onCheckedChanged` |
| **Morph Button** | `MorphButtonView` | `com.glassiphy.tabbar.btn` | `setBackdropBitmap`, `setBackdropMode`, `setGlassVariant`, `triggerAll`, `onButtonStateChanged` |
| **Liquid Morph Menu** | `LiquidMenuView` | `com.glassiphy.tabbar.menu` | `setBackdropBitmap`, `setBackdropMode`, `setGlassVariant`, `toggleMenu`, `onItemSelected` |
| **Glasses (Cards & Pills)** | `GlassesView` | `com.glassiphy.tabbar.glasses` | `setBackdropBitmap`, `setBackdropMode`, `setSmoothness`, `onItemTapped` |

> Every component extends `GLSurfaceView` with `RENDERMODE_WHEN_DIRTY`, immutable `glTexStorage2D` FBOs, tight `glScissor` caching, and `dp` conversion — so you can drop any component into any screen (and instantiate multiple independent copies) while keeping performance smooth even on budget Android devices.

## Assets
- `src/main/assets/image.png` — default backdrop wallpaper (optional; falls back to a teal gradient if omitted).
- `src/main/assets/Track@3x.png` — Switch sliding gradient mask (copied verbatim from `UiUi-main`).

## Dependencies
```kotlin
implementation("androidx.core:core-ktx:1.15.0") // Used for PathParser vector icons
```

`AndroidManifest.xml` must declare:
```xml
<uses-feature android:glEsVersion="0x00030000" android:required="true" />
```

## Notes
- `MainActivity.kt` keeps **only 1 active `GLSurfaceView` mounted at a time** when switching tabs so GPU memory stays minimal on budget devices.
- All shaders live verbatim in `core/shaders/Shaders.kt` and are shared across every component.
