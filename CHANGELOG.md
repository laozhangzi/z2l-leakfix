# Changelog

All notable changes to this project are documented in this file.

## [1.1.0] - 2026-12-12

### Changed

- Cleanup passes now run on a single scheduled executor; a new world change cancels the
  pending passes instead of stacking another four threads.
- `clearStalePlayers` / `clearStaleObject` now resolve fields through the inheritance chain,
  matching the rest of the reflection helpers.
- Watcher failures are logged once per distinct error instead of being swallowed silently.
- Thread names use the `z2l-leakfix` prefix.

### Added

- Mod logo (`icon.png`) and `issueTrackerURL` / `displayURL` metadata.
- `.gitattributes`, GitHub Actions build workflow, and this changelog.

### Fixed

- NeoForge dependency range is now capped at `[21.1.0,21.2)` so the mod is not loaded on
  newer NeoForge versions where the reflected fields no longer exist.

## [1.0.1] - 2026-12-09

### Changed

- Logging now uses SLF4J: INFO for actual cleanups, DEBUG for diagnostics, WARN for reflection
  failures. Entries go to `latest.log` with timestamps and levels.

## [1.0.0] - 2026-12-09

### Added

- Initial release: clears stale client caches (Presence Footsteps, Flywheel/Create,
  Sophisticated Core, Quark, Xaero, YesSteveModel, Touhou Little Maid, Immersive Melodies)
  and integrated-server caches (Tom's Simple Storage, Create: New Age, Create brass tunnels)
  when changing dimension, leaving a world or switching saves.
