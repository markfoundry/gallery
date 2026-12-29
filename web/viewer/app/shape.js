// What the grid, the library list and the lightbox share about a file's look: the shape of its picture and the word for its kind.

/** The width over height of an item, 4 to 3 when the manifest does not say (and never past 4 to 1 or 1 to 4). */
export const ratioOf = (item) => (item.width > 0 && item.height > 0 ? Math.min(4, Math.max(0.25, item.width / item.height)) : 4 / 3);

/** The word on a tile that has no picture: `Video`, `Photo`, or the file's own ending (`PDF`). */
export const kindLabel = (item) => (item.kind === 'video' ? 'Video' : item.kind === 'image' ? 'Photo' : (item.name.split('.').pop() ?? 'File').slice(0, 5).toUpperCase());
