# FogVisor v2.0 (One UI 9.5-Inspired Pro Edition for Galaxy S24 Ultra)

- **Fixed High-Res Viewfinder:** Proper `SurfaceTexture.setDefaultBufferSize()` + `ResolutionSelector` + distortion-free aspect ratio scaling.
- **True 12MP Full-Resolution Photo Capture:** Uses CameraX `ImageCapture` (`CAPTURE_MODE_MAXIMIZE_QUALITY`) with full-resolution FogVisor dehazing.
- **4K UHD Video Recording:** Built-in `VideoCapture` with OIS & audio.
- **Hardware Pro Mode:** Live ISO, Shutter Speed, and Manual Focus via `Camera2CameraControl`.
- **One UI 9.5 Single-Screen Controls:** Flash (OFF/AUTO/ON), Timer (2s/5s/10s), Aspect Ratio (3:4 / 9:16 / FULL), Horizon Leveler, Grid, and `.6x` to `10x` zoom bar.
