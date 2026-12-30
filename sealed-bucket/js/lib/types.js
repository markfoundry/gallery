// The file types shown in the browser, matched exactly. The service worker has the same list and loads nothing else of the viewer's
// code for it, so this file imports nothing.

/** The types the app writes, and the only ones shown inline; anything else is offered as a download (matched exactly, lower case). */
export const TYPES = Object.freeze({
  image: ['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/avif', 'image/gif'],
  video: ['video/mp4', 'video/quicktime', 'video/webm', 'video/x-matroska', 'video/3gpp'],
});

/** `'image'`, `'video'` or `'other'` for a type from a manifest: the exact strings above and nothing else (no case, no parameter, no prefix). */
export function typeClass(mime) {
  return TYPES.image.includes(mime) ? 'image' : TYPES.video.includes(mime) ? 'video' : 'other';
}
