const icons = {
  sound: '<path d="M3 10v4m4-8v12m5-15v18m5-15v12m4-8v4"/>',
  listen: '<path d="M3 14v-2a9 9 0 0 1 18 0v2M3 13v5a2 2 0 0 0 2 2h2v-8H5a2 2 0 0 0-2 2Zm18 0v5a2 2 0 0 1-2 2h-2v-8h2a2 2 0 0 1 2 2Z"/>',
  explore: '<circle cx="12" cy="12" r="9"/><path d="m15.5 8.5-2 5-5 2 2-5 5-2Z"/>',
  library: '<path d="M4 5h4v15H4zM10 5h4v15h-4zM16 6l3-1 4 14-4 1z"/>',
  friends: '<circle cx="9" cy="8" r="3"/><path d="M3 20v-2a5 5 0 0 1 5-5h2a5 5 0 0 1 5 5v2m1-15a3 3 0 0 1 0 6m2 3a5 5 0 0 1 3 4v2"/>',
  settings: '<path d="m9 3-1 3-3 1-2 4 2 2v3l3 3 3-1 3 1 3-3v-3l2-2-2-4-3-1-1-3Z" transform="translate(1 1)"/><circle cx="12" cy="12" r="3"/>',
  search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 4 4"/>',
  play: '<path fill="currentColor" stroke="none" d="M8 4.8v14.4a1 1 0 0 0 1.5.8l11-7.2a1 1 0 0 0 0-1.6l-11-7.2a1 1 0 0 0-1.5.8Z"/>',
  pause: '<path stroke-width="3.5" d="M9 6v12m6-12v12"/>',
  back: '<path d="m14 6-6 6 6 6"/>',
  right: '<path d="m9 6 6 6-6 6"/>',
  down: '<path d="m6 9 6 6 6-6"/>',
  close: '<path d="m6 6 12 12M18 6 6 18"/>',
  previous: '<path d="M6 6v12m13-12-10 6 10 6V6Z"/>',
  next: '<path d="M18 6v12M5 6l10 6-10 6V6Z"/>',
  rewind: '<path d="M3 11a9 9 0 1 1 4 8M3 5v6h6"/><path d="M8 11h1v5m7-5h-3v2h3v3h-3"/>',
  forward: '<path d="M21 11a9 9 0 1 0-4 8m4-14v6h-6"/><path d="M7 11h3l-2 2h2v3H7m7-5h3v5h-3z"/>',
  timer: '<circle cx="12" cy="13" r="8"/><path d="M12 9v4l2 2m-5-13h6m4 3 2 2"/>',
  bookmark: '<path d="M6 4h12v17l-6-4-6 4z"/>',
  chapters: '<path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"/>',
  more: '<path stroke-width="3" d="M12 5h.01M12 12h.01M12 19h.01"/>',
  download: '<path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4"/>',
  check: '<path d="m5 12 4 4L19 6"/>',
  filter: '<path d="M4 7h16M7 12h10m-7 5h4"/><circle cx="8" cy="7" r="1.5" fill="currentColor"/><circle cx="15" cy="12" r="1.5" fill="currentColor"/>',
  star: '<path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-2.9-5.6 2.9 1.1-6.2L3 9.6l6.2-.9L12 3Z"/>',
  arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>'
};

function icon(name, size = 22) {
  return `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${icons[name]}</svg>`;
}
