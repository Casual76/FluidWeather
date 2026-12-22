# Rejected cloud texture experiment

The generated cloud atlas below was tested in a private prototype on 2026-11-08. The user rejected its pasted appearance and full-height cloud placement. It is not shipped or loaded by the app/widget. The accepted direction restores the previous procedural cloud shapes, upper-sky composition and shared continuous atmospheric lighting.

Since 2026-12-22 the procedural clouds still live in the upper sky but dissolve towards the horizon instead of stopping at mid screen: see «Live sky» in `docs/weather-sky-rendering-contract.md`.

# Sky cloud atlas

Generated with the built-in imagegen tool for this prototype, 2026-11-08.
Asset: `core-ui/src/main/res/drawable-nodpi/cloud_atlas_v1.png`.
1536×1024 RGBA, six cells in three columns/two rows; alpha range0–254.
The atlas is shared by the app and static widget renderer, decoded once per owner;
it supplies cloud structure only. Sky, light/tint, coverage, depth and movement stay
programmatic. No real-location image or meteorological observation is represented.

Prompt:

+Production asset for a premium realistic weather renderer: ONE photorealistic cloud-sprite atlas, landscape 1536x1024 canvas, genuinely transparent alpha background. Exactly six separate cloud formations arranged in a clean 3-column by 2-row atlas, equal cells, generous transparent gutters and safe padding in each cell, no overlaps across cells. Each formation is a complete horizontally broad cloud mass, viewed from the ground looking slightly upward, not circular isolated cotton balls. Neutral daylight from upper left, white sunlit highlights and soft physically plausible neutral gray undersides, subtle fine turbulent vapor structure, volumetric depth with natural irregular wispy translucent edges. Top row: (1) broad fair-weather cumulus with flat base and organic billowing crown, (2) broken stratocumulus bank with flattened low layers, (3) wispy thin high-cloud veil stretched horizontally. Bottom row: (4) thick gray rain-cloud bank with a dense broad underside and layered front edge, (5) soft pale stratus cloud sheet for drizzle, (6) towering dense storm cloud mass with dark charcoal-gray base and bright textured upper volume. All six need detailed photographic cloud texture rather than blurred blobs, cartoons, plastic 3D balls, or painterly brushwork. The transparent air around and between clouds must contain no sky color, checkerboard artwork, ground, sun, moon, rain, lightning, stars, text, labels, grid lines, borders, or shadows cast on a background. Clouds only, suitable for tinting and compositing over a separately rendered sky.
