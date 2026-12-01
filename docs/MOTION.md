# Motion

Veil's motion pass maps values from the resources of a shipped Google Messages APK into Jetpack Compose. Those resources were inspected from a local extraction that is not part of this repository (the APK and its decompiled tree are third-party material and must not be redistributed). Resource paths named below therefore refer to that local extraction, not to files in this repo. This is a static-resource reconstruction, not a runtime recording or a guarantee of pixel-identical behaviour.

## Extracted tokens

`app/src/main/kotlin/app/veil/ui/theme/Motion.kt` owns the Compose representations.

### Durations

Source: `values/integers.xml` (`m3_sys_motion_duration_*`).

| Token | Milliseconds |
| --- | ---: |
| `Short1` | 50 |
| `Short2` | 100 |
| `Short3` | 150 |
| `Short4` | 200 |
| `Medium1` | 250 |
| `Medium2` | 300 |
| `Medium3` | 350 |
| `Medium4` | 400 |
| `Long1` | 450 |
| `Long2` | 500 |
| `Long3` | 550 |
| `Long4` | 600 |

### Easing

Sources: `values/dimens.xml`, `values/strings.xml`, `interpolator/*.xml`, and `anim/expressive_spatial_interpolator.xml` (the source of `ExpressiveSpatial`, used by `anim/transition_shared_axis_*`).

| Token | Curve |
| --- | --- |
| `Standard` | `cubic-bezier(0.2, 0, 0, 1)` |
| `StandardDecelerate` | `cubic-bezier(0, 0, 0, 1)` |
| `StandardAccelerate` | `cubic-bezier(0.3, 0, 1, 1)` |
| `EmphasizedAccelerate` | `cubic-bezier(0.3, 0, 0.8, 0.2)` |
| `EmphasizedDecelerate` | `cubic-bezier(0.1, 0.7, 0.1, 1)` |
| `AndroidDecelerate` | `1 - (1 - t)^2` |
| `AndroidAccelerate` | `t^2` |
| `ExpressiveSpatial` | `cubic-bezier(0.38, 1.21, 0.22, 1)`; extracted but not wired |

The standalone emphasized interpolators above are not the same as the normalized segments of the composite emphasized path. `Emphasized` reproduces `m3_sys_motion_easing_emphasized_path_data` and `fast_out_extra_slow_in`:

```text
M 0,0
C 0.05,0 0.133333,0.06 0.166666,0.4
C 0.208333,0.82 0.25,1 1,1
```

Normalized by segment, this is `cubic-bezier(0.3, 0, 0.8, 0.15)` over the first sixth, reaching `0.4`, followed by `cubic-bezier(0.05, 0.7, 0.1, 1)` over the remaining five sixths.

The reaction-sheet resources reference `@android:anim/decelerate_interpolator` and `@android:anim/accelerate_interpolator`. Those framework interpolators use their default factor of `2.0`, hence the quadratic formulas above.

## Applied specifications

### Screen navigation

Sources:

- `anim-v34/shared_x_axis_activity_open_enter.xml`
- `anim-v34/shared_x_axis_activity_open_exit.xml`
- `anim-v34/shared_x_axis_activity_close_enter.xml`
- `anim-v34/shared_x_axis_activity_close_exit.xml`

Implementation: `app/src/main/kotlin/app/veil/ui/VeilApp.kt`.

- Incoming screen translates from `+25%` width on push, or `-25%` on pop.
- Outgoing screen translates to the opposite `25%` offset.
- Spatial travel uses `Long1` (450 ms) with the composite `Emphasized` path.
- Incoming alpha runs for `Medium3` (350 ms), delayed by `Short2` (100 ms), with `StandardDecelerate`.
- Outgoing alpha runs for `Short2` (100 ms) with `StandardAccelerate`.
- `NavigationState` stores the stack and direction together so rapid push/pop operations cannot desynchronize the slide direction.

### Message entrance

Source: `anim/m3_motion_fade_enter.xml`.

Implementation: `app/src/main/kotlin/app/veil/ui/feature/ChatScreen.kt`.

- Alpha `0 -> 1`.
- Scale `0.8 -> 1`.
- Duration `Medium4` (400 ms).
- Easing `EmphasizedDecelerate`, using the standalone resource curve rather than the composite path segment.
- Transform origin is the sender-side bottom corner. The resource itself pivots at `50%/50%`; Veil moves the origin to the sender corner so the growth matches its tailless bubble shape.

The visible transcript is snapshotted when a conversation opens. Existing history does not replay its entrance; the first message arriving in an empty chat does. A message is marked settled after its entrance completes or is cancelled, preventing lazy-list re-entry from replaying it.

Bubble corners come from `values/dimens.xml`: `conversation_bubble_large_corner = 20dp` and `conversation_bubble_small_corner = 4dp`.

### Reaction picker

Sources:

- `anim/reaction_bottom_sheet_slide_in.xml`
- `anim/reaction_bottom_sheet_slide_out.xml`

Implementation: `app/src/main/kotlin/app/veil/ui/feature/ChatScreen.kt`.

- Enter: translate from `100%` height over `Medium4` (400 ms) with `AndroidDecelerate`.
- Exit: translate to `100%` height over `Medium3` (350 ms) with `AndroidAccelerate`.
- Veil expands/shrinks the row while it slides. This preserves the timing and curve but is an in-place approximation of Messages' bottom sheet, not the same container or gesture model.

### Home and secondary feedback

These are Veil adaptations using the extracted tokens; they are not direct copies of a single Messages resource.

- Empty/list crossfade: 300 ms `StandardDecelerate` in, 150 ms `StandardAccelerate` out.
- Connection banner: 300 ms vertical expand/fade in, 200 ms shrink plus 150 ms fade out.
- FAB entrance: 350 ms `EmphasizedDecelerate`, alpha `0 -> 1`, scale `0.8 -> 1`.
- Emoji picker: 200 ms vertical expand/shrink with short fades.
- Reaction summary: 300 ms fade in, 150 ms fade out.

## Fidelity limits

- Static decompilation establishes resource values, not runtime choreography, touch behavior, or perceived timing on a specific device.
- `MainActivity` sets `FLAG_SECURE`, so screenshots and screen recording are blocked. Visual QA must be manual on an authorized test device.
- The shared-axis resources' `android:showBackdrop` window backdrop is not reproduced by Compose `AnimatedContent`.
- The reaction picker is an expanding row under the bubble, not a modal bottom sheet.
- Consecutive-message grouping and tail-shape changes are not implemented; this pass changes motion and retains per-bubble corner treatment.
- Screens outside Home and Chat have not received a full Messages-specific motion pass.
- Compose and Android View use different animation schedulers and interpolator implementations, so exact frame-by-frame equivalence is not claimed.

## Verification

Passed on 2026-11-30:

```bash
./gradlew.bat :app:compileDebugKotlin
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The unit suite includes `MotionTest`, which checks the composite path anchors, monotonicity, bounds, and the framework quadratic interpolators. Lint completes with no errors; existing unrelated warnings remain.

Not yet verified: on-device feel, rapid-navigation interruption, reduced-motion settings, and side-by-side comparison against Google Messages.

## Manual device checklist

Use an authorized test device and non-sensitive content.

- [ ] Push and pop slide in opposite directions.
- [ ] Rapid push/pop interruption uses the direction of the newest navigation.
- [ ] Opening a populated chat does not replay history entrances.
- [ ] The first message in an empty chat animates.
- [ ] New incoming and outgoing messages animate once.
- [ ] Scrolling a message out of view and back does not replay its entrance.
- [ ] Reaction picker enter/exit timing feels consistent with the resource specification.
- [ ] Connection banner expands and collapses without clipping.
- [ ] FAB entrance does not replay during ordinary recomposition.
- [ ] Behavior remains usable with animation duration scale reduced or disabled.
