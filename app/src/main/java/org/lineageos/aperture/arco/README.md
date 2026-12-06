<!--
SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
SPDX-License-Identifier: GPL-3.0-or-later
-->

# Multi-frame photos (from Arco)

`MultiFrameProcessor`, `Shaders`, `Gl`, `ParallelJpeg` and `BurstPlanner` come from
[Arco](https://github.com/giannoccarol/cityman-camera) (GPL-3.0-or-later), a Camera2 app that merges a burst of
RAW frames on the GPU (tile alignment, robust merge, noise model, demosaic, tone mapping). Because of that
licence, a build that includes this folder is GPL-3.0-or-later as a whole; the rest of Aperture is Apache-2.0.

Changes to the Arco files: the package; `LensShadingMap` (which cannot be built outside the framework) replaced by
`ShadingMap`; the planner knows about cameras without optical stabilisation; the tone gain follows the burst's
under-exposure (`MultiFrameProcessor.toneGain`), fitted against the BlackBerry KEY2's own JPEGs.

## How a photo is taken (`ArcoBurst`)

CameraX gives RAW frames in memory (`ImageCapture` with the RAW output format), but not the capture results
that Arco's Camera2 code used. What replaces them:

| Needed | Source |
|---|---|
| white balance gains | `AsShotNeutral` of a metering DNG (matches the HAL's gains to 0.5 %) |
| lens shading map | `GainMap` opcodes of the same DNG (matches the HAL's map to 0.1-0.6 %) |
| black / white level, CFA | the same DNG |
| ISO of the scene | DNG header. **The exposure time in the header is not reliable** (frames at 8 ms said 4 ms) |
| brightness to restore | measured from the pixels: metering frame vs burst frame (`RawStats.ratio`) |
| colour matrix | **not in the DNG.** Table of the HAL's matrices measured on a KEY2, interpolated by red/blue gain (`ArcoColor`) |

Sequence: DNG at auto exposure → plan (`BurstPlanner`) → AE off, ISO and exposure fixed, AWB locked, through
`Camera2CameraControl` (Aperture's own options are saved and put back) → N RAW frames in memory, each merged on
the GPU thread while the next is captured → finish, JPEG, save to `DCIM/Camera`.

## Limits

* Rear camera only; needs RAW, manual sensor control and OpenGL ES 3.1.
* No highlight frames (bracketing), no gyroscope: with no optical stabilisation and no shake data the longest
  handheld frame is 50 ms (a guess, not measured).
* ISO is capped at the sensor's analog maximum (1600 on the KEY2): above it the HAL did not apply what was asked
  and the merge dropped every frame.
* The colour matrix table comes from 11 captures on one phone.
* The metering DNG costs about 0.4 s per photo.
* Not tried: front camera, zoom above 1x, HDR scene mode, video.
* Manual ISO/shutter set in Aperture's Pro controls are used as the plan.
