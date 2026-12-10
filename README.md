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
6. Client receives changed sections, binds the shared field to its light queries and requests bounded vanilla mesh rebuilds. Compare F3 block light, command results and actual brightness. This is native vanilla light shading for the first integration test, not the finished industrial renderer.

## Architecture roadmap
- Stage 2: authoritative section sync, client field and GPU upload; debug visualization.
- Stage 3: world render integration, position/depth/normal buffers and direct surface lighting.
- Stage 4: voxel acceleration structure, visibility, PBR, multi-bounce GI, temporal accumulation and denoising; PTGI-class quality is a long-term target, not a benchmark yet.
- Stage 5: fixtures, controls, gameplay integration and performance/compatibility validation.

Shared lighting data is the contract. GPU quality may alter visual noise, reflections and shadows but must not alter authoritative gameplay brightness. Indirect lighting policy for gameplay and HDR-to-0–15 mapping need further design and measurement.

## GPU compatibility milestone
No custom graphics context, no vendor extensions and no replacement of Minecraft's renderer. A render-thread one-shot smoke test compiles GLSL 150, draws into private 2x2 RGBA8/RGBA16F framebuffers and compares all four pixels to expected values. Captures/restores the GL bindings and state it changes. Logs vendor, renderer, GL/GLSL version, limits and reported compute/SSBO support; compute/SSBO and texture array execution are NOT yet tested. The result is a diagnostic backend candidate only, not a finished rendering backend. A failed test does not disable gameplay or synchronized vanilla lighting. Native driver failures cannot be caught reliably. Use JVM flag -Dindustriallight.skipGpuTest=true to skip automatic execution; /industriallightclient gpu requests a manual rerun. /industriallightclient status reports received section count and test result. Inspect latest.log for IndustrialLight GPU lines.

Section packets are bounded to 4096 packed cells, sent differentially to players within five sections of a field in each axis, maximum eight changes per five server ticks per player. Removal packets take precedence; client state resets on dimension/connection change. This is a prototype proximity-based subscription, not yet full chunk-watch integration. Vanilla brightness can lag while solver/network/mesh queues converge. The final GPU field upload and physically based lighting pass remain future work.

The HDR path additionally tests a private R32UI 2x2x2 volume using usampler3D/texelFetch, decodes RGB and gameplay level in GLSL 150, and verifies four distinct voxel samples against CPU expectations. The test restores indexed draw-buffer-0 blend/color mask and pixel transfer state; it does not modify other draw-buffer masks. A failure identifies an unverified field format, not a reason to blacklist any GPU vendor.

## Milestone 2 — experimental surface pass
Compute/SSBO: core OpenGL 4.3 / GLSL 430 dispatch writes eight uints, uses shader-storage/buffer-update barriers, and compares CPU readback. The renderer does not require the compute path; GLSL 150 + integer texture/HDR probe gates the experimental raster path. Diagnostics also appear in chat. No vendor-specific quality blacklist.
The surface pass stores a persistent camera-section-aligned 80³ R32UI texture (2,048,000 bytes). Unchanged sections are not uploaded until the volume origin moves. CPU section array x,z,y ordering is preserved. The pass samples the existing main color and depth after world rendering, reconstructs camera-relative position with inverse projection*model-view, estimates a surface normal from depth derivatives and reads the authoritative adjacent air cell. It writes to a private RGBA16F color target then blits color only; no depth replacement, no full renderer replacement. The current light mode is a deliberately mild linear-space enhancement of vanilla-shaded color, not independent physical relighting or true HDR scene rendering. Debug mode colors visible lit surfaces by the field level. Glass, alpha geometry, depth discontinuities, fog and post-processing can be inaccurate; test opaque surfaces first.
Commands: /industriallightclient surface off|light|debug ; /industriallightclient status reports approximate allocated field+color bytes, cumulative section uploads and CPU submission time (not GPU time). Off leaves gameplay and vanilla synchronized brightness unchanged. JVM -Dindustriallight.disableSurface=true disables initial activation. Fabulous and detected Iris/Oculus are conservatively skipped; no shader-pack integration yet. Field radius for this pass is limited to five sections per axis. Native driver failure cannot be caught reliably.

GPU elapsed is sampled with nonblocking OpenGL 3.3 timestamp pairs around the pass (including uploads/blit), if available. The readback is checked for availability before querying results. It is not whole-frame GPU time or a benchmark. Empty light fields and disabling the pass release its private resources.
