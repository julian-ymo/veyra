# Snapline

A street-photography camera for Android, inspired by the way Ricoh GR cameras work, with **recipes**.

- **Every camera on the phone.** Finds every back camera, including the hidden lenses behind a "logical" multi-camera, and shows their real full-frame focal lengths on a ruler (e.g. 12 · 23 · 66 mm). It adds 28 / 35 / 50 mm crops from the main camera. Phones with 1 camera get the main lens plus the crops.
- **Recipes.** There are 12 base looks (Standard, Vivid, Monotone, Soft/Hard Mono, Hi-Con B&W, Positive Film, Negative Film, Bleach Bypass, Retro, Cross Process, HDR Tone). Each one can be adjusted with saturation, hue, key, contrast, highlight and shadow contrast, shading, grain, toning and white-balance shift. The viewfinder shows the recipe live, from the same colour table that's used to save the photo. Swipe on the viewfinder to change recipe. U1–U3 hold your three favourite recipes. Recipes can be shared and imported as text codes.
- **Exposure modes:** P / Av / Tv / TAv / M, with tap-to-change dials for shutter, aperture (only on phones with a real aperture), ISO and EV.
- **Focus:** Snap focus (1 m – ∞), AF with tap-to-focus, and MF with focus peaking.
- **RAW:** saves a DNG next to every JPG when the phone supports it. In the gallery you can render the photo again from its RAW file with a different recipe.
- **ND (imitated):** blends 4–64 frames for motion blur.
- **Drive modes:** interval composite (keeps the brightest pixels, for star and light trails) and multi-exposure.
- **Shooting aids:** aspect ratios 3:2 / 4:3 / 1:1 / 16:9, a frame-rotate button, an electronic level, a highlight warning (zebra), a grid, and the volume keys as a shutter.
- **First launch:** a screen shows which cameras and features this phone supports.

Photos are saved to `DCIM/Snapline`.

## Build

GitHub Actions builds every push to `main` and publishes the APK under **Releases**.
The signing key is kept in the repo (`app/snapline.jks`), so each new APK installs over the old one.

Needs Android 7.0 (API 24) or newer, and OpenGL ES 2.
