# Industrial Light
Minecraft 1.21.1 · NeoForge 21.1.268 · Java 21 · MIT.

## Milestone 1 — authoritative direct-light field
Experimental core, not a release. The creative-only probe lamp deliberately emits zero native block light. Its downward direct illumination is solved on the server, stored in immutable 16³ sections (packed linear RGB and 0–15 scalar), and merged with vanilla block/raw brightness on query. No fake light blocks. The radius is 16 blocks and collision shapes stop direct rays. Unloaded chunks are skipped, not loaded. A dimension-wide candidate budget of 1024 per tick and round-robin batches bound solver work; section merging and invalidation have separate costs. Source changes and nearby block/chunk mutations invalidate contributions. The solver currently runs on the owner thread; no unsafe async world reads.

The first version uses max-channel/max-scalar overlap, not physical additive irradiance. Glass currently occludes. Changes can temporarily darken an area while recomputing. Frequent block edits may delay convergence. Modded light-engine replacements are not yet tested.

## Test
1. Build with Java 21: ./gradlew build (Windows: gradlew.bat build).
2. In a dark enclosed room place a test lamp on the ceiling via creative tab or /give @s industriallight:probe_lamp.
3. /industriallight status shows source count, pending jobs and published sections.
4. /industriallight sample ~ ~ ~ reports the actual field, vanilla API block/raw brightness and RGB at a loaded coordinate. Wait until pending=0. Near the source, block brightness should match the field if no other brighter vanilla source exists.
5. Empty-hand right click cycles 15 -> 0 -> 1 ... 15. Compare levels and test a solid wall between lamp and sample. Break and reload to check invalidation.
6. This stage is server-only. Vanilla client appearance and F3 client light are NOT yet synchronized; use the command. No GLSL renderer or GI in this commit.

## Architecture roadmap
- Stage 2: authoritative section sync, client field and GPU upload; debug visualization.
- Stage 3: world render integration, position/depth/normal buffers and direct surface lighting.
- Stage 4: voxel acceleration structure, visibility, PBR, multi-bounce GI, temporal accumulation and denoising; PTGI-class quality is a long-term target, not a benchmark yet.
- Stage 5: fixtures, controls, gameplay integration and performance/compatibility validation.

Shared lighting data is the contract. GPU quality may alter visual noise, reflections and shadows but must not alter authoritative gameplay brightness. Indirect lighting policy for gameplay and HDR-to-0–15 mapping need further design and measurement.
