# Android visual implementation — first owner-reviewable slice

**Status:** owner-authorized implementation, 30 November 2026  
**Umbrella:** #672  
**Platform:** Android only  
**Branch:** `design/android-visual-refresh-20261130`

## Combined approved direction

This implementation combines two complementary decisions:

1. **18 November descriptive language:** light-gray canvas, white cards/surfaces, consistent 12–16dp card radii, minimal iconography, clear grouping and readable hierarchy.
2. **25 November concrete identity:** ICQ 2003 character with restrained Apple/macOS polish and the green glossy five-petal ICQ flower.

The combined direction is a clean light-gray/white interface, restrained glossy depth, and recognizable green ICQ identity. No Windows-XP styling, blue-violet branding, heavy glass blur, ornamental gradients or decorative animation.

## First implementation slice

- Add a semantic Android palette and Material 3 theme.
- Route the existing legacy screen palette aliases through the semantic tokens so existing screens begin using the new light/green identity without changing their behavior.
- Apply shared 10/14/20dp control/card/dialog shape roles.
- Preserve all current navigation, provider routing, queue semantics, owner approval, biometric lock, backup/recovery, permission handling and security behavior.

## Device-specific isolation

This branch and PR contain Android source and Android-specific visual evidence only. iOS, Windows Desktop and Windows Agent design/implementation must each use separate branches and focused PRs. Shared design tokens may be referenced, but platform source and review histories must not be mixed.

## Acceptance for the next test build

- Exact-head Android compile and relevant UI/unit tests pass.
- Validate at 360dp width and a device-sized viewport, including keyboard/insets and long text.
- Verify accessible contrast, focus/disabled/error states and 48dp touch targets.
- Capture emulator/device screenshots in the next test build so the owner can review the actual Android UI.
- Do not claim full redesign completion from this foundation slice; remaining Android screens, native launcher/icon assets and detailed per-screen spacing still require follow-up in this same Android-only workstream.
