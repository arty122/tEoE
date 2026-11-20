#version 330

// tEoE Map: celle di un tile ridotte a un quadrato centrale di lato TEOE_INSET (SPEC 7.3, tracce sottili
// dell'overlay). Come core/position_tex_color.fsh, piu' il ritaglio. TEOE_INSET arriva come #define dalla pipeline.

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};

uniform sampler2D Sampler0;

in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

// Celle per lato della texture di un tile (Lod.TILE_SIZE).
const float TILE_CELLS = 256.0;
// Sotto i 3 pixel fisici per cella il ritaglio non si distingue: cella intera e opaca.
const float MIN_CELL_PIXELS = 3.0;

void main() {
    vec4 color = texture(Sampler0, texCoord0) * vertexColor;
    if (color.a == 0.0) {
        discard;
    }
    vec2 cell = texCoord0 * TILE_CELLS;
    vec2 cellsPerPixel = fwidth(cell);
    vec2 dist = abs(fract(cell) - 0.5);
    // Si tiene il pixel se la sua impronta tocca il quadrato centrale: ogni cella ha almeno un pixel.
    if (any(greaterThanEqual(dist - cellsPerPixel * 0.5, vec2(TEOE_INSET * 0.5)))) {
        discard;
    }
    if (max(cellsPerPixel.x, cellsPerPixel.y) * MIN_CELL_PIXELS > 1.0) {
        color.a = vertexColor.a;
    }
    fragColor = color * ColorModulator;
}
