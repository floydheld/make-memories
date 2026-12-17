'use strict';
// The tour's pictures: little scenes of the app, drawn in HTML and SVG on a stage of 320 × 380 that is scaled to the room it gets (see fit),
// most of them in a phone whose screen is 174 × 368. Each scene is its markup and its steps: at their times they add classes to the stage
// ("a b c": all of them stay till the end), set data-i (the photo shown, see viewer) or run a function; scenes.css moves things by them.
// It plays once. Then it stays as it ends, or (frames) is laid out as the screens it went through, still, side by side, each as it was after
// so many steps: to look at in peace. A tap plays it again. Words in the pictures are the app's own, which is in English; the labels around
// them are the reader's language (L).

let uid = 0;
// an icon of the app's own (see icons.js)
const I = (name, cls = '') => { const [vb, body] = ICONS[name]; return `<svg class="i ${cls}" viewBox="${vb}">${body}</svg>`; };
// closing has no icon of the app's own
ICONS.close = ['0 0 24 24', '<path d="M6 6l12 12M18 6L6 18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>'];
const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

// ---- photos: little landscapes, made up, so the tour needs no pictures of anyone ----
const PICS = {
  castle: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#78b2e6"/><stop offset=".75" stop-color="#d4ebfa"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><ellipse cx="20" cy="18" rx="12" ry="3.2" fill="#fff" opacity=".85"/><ellipse cx="78" cy="12" rx="9" ry="2.4" fill="#fff" opacity=".7"/>
    <path d="M0 60Q22 46 42 55T82 48T100 52V100H0Z" fill="#93b98c"/>
    <rect x="40" y="40" width="20" height="26" fill="#efe7d9"/><path d="M39.5 40L50 31L60.5 40Z" fill="#5a6780"/>
    <rect x="34.5" y="29" width="6.5" height="37" fill="#e9e0d0"/><path d="M34 29L37.75 17L41.5 29Z" fill="#55627a"/>
    <rect x="58" y="34" width="5.5" height="32" fill="#e5dccb"/><path d="M57.5 34L60.75 24.5L64 34Z" fill="#55627a"/>
    <rect x="46" y="27" width="3.4" height="6" fill="#ece3d4"/><path d="M45.6 27L47.7 21.5L49.8 27Z" fill="#55627a"/>
    <g fill="#a3927c"><rect x="43" y="45" width="1.6" height="3"/><rect x="47" y="45" width="1.6" height="3"/><rect x="51" y="45" width="1.6" height="3"/><rect x="55" y="45" width="1.6" height="3"/>
    <rect x="43" y="53" width="1.6" height="3"/><rect x="47" y="53" width="1.6" height="3"/><rect x="51" y="53" width="1.6" height="3"/><rect x="55" y="53" width="1.6" height="3"/>
    <rect x="37" y="36" width="1.5" height="3"/><rect x="37" y="44" width="1.5" height="3"/><rect x="60" y="41" width="1.4" height="3"/></g>
    <path d="M0 100V68Q6 58 12 66Q17 54 24 64Q30 58 34 68Q38 64 41 72V100Z" fill="#2f5c35"/>
    <path d="M100 100V62Q94 54 88 62Q82 52 76 64Q70 60 66 70Q62 68 59 76V100Z" fill="#376c3d"/>
    <path d="M0 100V84Q25 76 50 82T100 80V100Z" fill="#264d2b"/><path d="M28 100Q44 88 70 85L75 87Q52 92 43 100Z" fill="#cfc9bc" opacity=".85"/>`,
  lake: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#9cc1e6"/><stop offset=".6" stop-color="#f4dcb6"/></linearGradient>
    <linearGradient id="${g}w" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#78a9c8"/><stop offset="1" stop-color="#2d5c7e"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><circle cx="76" cy="30" r="5" fill="#fff4da" opacity=".9"/>
    <path d="M0 56L18 30L30 42L45 20L60 40L72 27L100 52V62H0Z" fill="#7b92b3"/>
    <path d="M45 20L40.5 27L43.5 26L45 29L47 26L50 27.5Z M18 30L14.8 35L18 33.6L21 35Z M72 27L68.8 31.5L72 30.4L75.2 31.5Z" fill="#fff"/>
    <path d="M0 61L14 47L28 58L40 49L58 60L76 50L100 62V64H0Z" fill="#58709a"/>
    <rect y="62" width="100" height="38" fill="url(#${g}w)"/><path d="M0 63L14 75L28 66L40 73L58 64L76 72L100 63Z" fill="#58709a" opacity=".35"/>
    <path d="M30 80h18M56 86h22M12 90h14" stroke="#cfe6f5" stroke-width=".8" opacity=".6"/>
    <path d="M0 64L4 54L8 64ZM6 64L10 51L14 64ZM88 64L92 55L96 64Z" fill="#26402b"/>`,
  autumn: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#f6bf73"/><stop offset=".7" stop-color="#fde8c4"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/>
    <path d="M0 52Q18 22 36 36Q50 14 66 32Q80 24 100 40V100H0Z" fill="#a8693f"/><path d="M50 18l-5 9 4-1 2 3 2-3 3 1Z" fill="#fff" opacity=".8"/>
    <path d="M0 66Q30 50 60 62T100 58V100H0Z" fill="#d58a3b"/>
    <g><circle cx="12" cy="66" r="7" fill="#e86f2a"/><circle cx="24" cy="62" r="6" fill="#f2b134"/><circle cx="70" cy="64" r="7" fill="#c9452c"/><circle cx="84" cy="60" r="6" fill="#f0a030"/><circle cx="94" cy="66" r="5" fill="#e3762e"/></g>
    <path d="M12 72v6M24 67v8M70 70v8M84 65v8" stroke="#5a3a22" stroke-width="1.4"/>
    <path d="M0 100V80Q50 70 100 78V100Z" fill="#8a6a2e"/><path d="M38 100Q48 84 56 76L60 77Q54 88 52 100Z" fill="#c8a56a" opacity=".7"/>`,
  meadow: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#a9d3f2"/><stop offset=".6" stop-color="#eef8ff"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><ellipse cx="62" cy="20" rx="14" ry="3.6" fill="#fff" opacity=".9"/>
    <path d="M0 52Q30 38 60 48T100 44V100H0Z" fill="#a7c98f"/><path d="M0 64Q40 52 100 62V100H0Z" fill="#79a862"/>
    <g fill="#ef8a5b"><circle cx="14" cy="76" r="2.4"/><circle cx="40" cy="84" r="2.8"/><circle cx="72" cy="78" r="2.2"/><circle cx="88" cy="90" r="3"/><circle cx="24" cy="92" r="3"/></g>
    <g fill="#f5b3c3"><circle cx="30" cy="72" r="2"/><circle cx="58" cy="88" r="2.6"/><circle cx="80" cy="70" r="1.8"/><circle cx="8" cy="88" r="2.2"/></g>
    <g fill="#fff8e8"><circle cx="50" cy="74" r="1.8"/><circle cx="66" cy="94" r="2.4"/><circle cx="94" cy="76" r="1.6"/><circle cx="34" cy="96" r="2"/></g>
    <g fill="#f2c14e"><circle cx="40" cy="84" r="1"/><circle cx="88" cy="90" r="1.1"/><circle cx="24" cy="92" r="1.1"/><circle cx="58" cy="88" r=".9"/></g>`,
  beach: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#ff8c6b"/><stop offset=".55" stop-color="#ffd294"/></linearGradient>
    <linearGradient id="${g}s" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#5a74a8"/><stop offset="1" stop-color="#263f6b"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><circle cx="50" cy="54" r="12" fill="#fff1c2"/>
    <rect y="56" width="100" height="30" fill="url(#${g}s)"/><path d="M40 60h20M43 64h14M46 68h8M48 72h4" stroke="#ffe2a6" stroke-width="1.2" opacity=".8"/>
    <path d="M0 84Q50 74 100 84V100H0Z" fill="#e9c38f"/>
    <path d="M84 86Q82 66 78 52" stroke="#3b2a1e" stroke-width="1.8" fill="none"/>
    <path d="M78 52Q70 46 62 50Q70 48 78 53Q76 44 70 40Q78 44 79 52Q84 42 92 42Q84 46 79 53Q88 50 94 56Q86 52 78 53Z" fill="#2c3a24"/>`,
  city: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#141b36"/><stop offset="1" stop-color="#40406e"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><circle cx="78" cy="20" r="6" fill="#f4ecd0"/><circle cx="81" cy="18" r="5.4" fill="#1a2240"/>
    <g fill="#1f2540"><rect x="2" y="48" width="16" height="52"/><rect x="20" y="34" width="14" height="66"/><rect x="36" y="56" width="12" height="44"/><rect x="50" y="26" width="16" height="74"/><rect x="68" y="44" width="14" height="56"/><rect x="84" y="38" width="16" height="62"/></g>
    <g fill="#ffd77a"><rect x="5" y="54" width="3" height="3"/><rect x="11" y="62" width="3" height="3"/><rect x="23" y="40" width="3" height="3"/><rect x="28" y="52" width="3" height="3"/><rect x="23" y="70" width="3" height="3"/>
    <rect x="53" y="32" width="3" height="3"/><rect x="59" y="44" width="3" height="3"/><rect x="53" y="60" width="3" height="3"/><rect x="72" y="50" width="3" height="3"/><rect x="76" y="66" width="3" height="3"/><rect x="88" y="44" width="3" height="3"/><rect x="93" y="58" width="3" height="3"/><rect x="39" y="62" width="3" height="3"/></g>`,
  snow: g => `<defs><linearGradient id="${g}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#6aa6dc"/><stop offset="1" stop-color="#e5f1fb"/></linearGradient></defs>
    <rect width="100" height="100" fill="url(#${g})"/><path d="M0 60L24 26L40 44L58 18L78 40L100 30V100H0Z" fill="#f4f8fc"/>
    <path d="M24 26L18 34L26 36ZM58 18L52 28L62 30ZM100 30L90 38L100 42Z" fill="#c9d9ea"/>
    <path d="M0 74Q50 62 100 72V100H0Z" fill="#ffffff"/><path d="M10 74L15 58L20 74ZM18 76L24 54L30 76ZM78 72L83 58L88 72Z" fill="#2c5137"/>`,
  // a pocket shot: dark, blurred, a finger in the corner
  pocket: g => `<defs><radialGradient id="${g}" cx=".4" cy=".6" r=".9"><stop offset="0" stop-color="#4a3a31"/><stop offset="1" stop-color="#0e0b0a"/></radialGradient>
    <filter id="${g}b"><feGaussianBlur stdDeviation="5"/></filter></defs>
    <rect width="100" height="100" fill="url(#${g})"/><ellipse cx="92" cy="12" rx="34" ry="20" fill="#c98e78" filter="url(#${g}b)"/>
    <ellipse cx="30" cy="80" rx="26" ry="8" fill="#6b5a4c" filter="url(#${g}b)" opacity=".7"/>`,
  // an old scan, faded, for the photo without a date
  scan: g => PICS.beach(g) + `<rect width="100" height="100" fill="#e8c9a0" opacity=".38"/><rect width="100" height="100" fill="none" stroke="#f3ead8" stroke-width="6"/>`,
};
const svgPic = name => `<svg viewBox="0 0 100 100" preserveAspectRatio="xMidYMid slice">${PICS[name]('g' + (uid++))}</svg>`;
const pic = (name, cls = '', style = '') => `<div class="pic ${cls}" style="${style}">${svgPic(name)}</div>`;

// what the info at the top says for each photo: file name, date, where the date is from, place
const INFO = {
  castle: ['20240612_113045.jpg', '2024.06.12 11:30', 'Taken (EXIF)', 'Schwangau'],
  lake: ['20240608_174512.jpg', '2024.06.08 17:45', 'Taken (EXIF)', 'Lindau'],
  autumn: ['20231013_102233.jpg', '2023.10.13 10:22', 'Taken (EXIF)', 'Oberstdorf'],
  meadow: ['20240612_142010.jpg', '2024.06.12 14:20', 'Taken (EXIF)', 'Füssen'],
  beach: ['IMG_4821.HEIC', '2024.08.03 20:41', 'Taken (EXIF)', 'Sirmione'],
  city: ['20241231_235912.jpg', '2024.12.31 23:59', 'Taken (EXIF)', 'Wien'],
  snow: ['20250201_111502.jpg', '2025.02.01 11:15', 'Taken (EXIF)', 'Lech'],
  pocket: ['20240612_113102.jpg', '2024.06.12 11:31', 'Taken (EXIF)', 'Schwangau'],
  scan: ['IMG-20190714-WA0012.jpg', '2019.07.16 18:22', 'File modified', 'no GPS'],
};

// a finger (not .f: the steps' classes on the stage are single letters)
const finger = (cls = 'f1') => `<i class="fg ${cls}"></i>`;
const phone = (inner, cls = '', style = '') => `<div class="phone ${cls}" style="${style}"><div class="screen">${inner}</div></div>`;
const head = (name, extra = '') => { const [f, d, s, p] = INFO[name]; return `<div class="l1"><span>Camera</span> · <span>${f}</span></div><div class="l2"><span>${d}</span><span class="src">${s}</span><span class="pl">${p}</span>${extra}</div>`; };
const badge = kind => `<span class="bdg ${kind}">${kind === 'trash' ? I('trash') : I('thumb_up')}</span>`;
// the button for a folder: an arrow, or the thumbs up once marked for it
const folderPill = (root, folder, cls = '') => `<div class="pill ${cls}"><span class="pi">${I('arrow_forward', 'arr')}${I('thumb_up', 'thumb')}</span><span class="pt"><small>${root}</small><b>${folder}</b></span></div>`;

// The gallery: the info at the top, the photo, the previews of the one before and after, the menu button and (pill) the button for a folder.
// pics are the photos in order; data-i on the stage is the one shown (see viewerRules). marks: badges on them from the start, by index.
function viewer(o = {}) {
  const pics = o.pics || ['lake', 'castle', 'autumn', 'meadow', 'beach'];
  const marks = o.marks || {};
  const cell = (p, k) => `<div class="cell" style="left:${k * 100}%">${pic(p)}${marks[k] ? badge(marks[k]) : ''}<span class="mk mk${k}">${badge('thumb')}</span><span class="tk tk${k}">${badge('trash')}</span></div>`;
  return `<div class="v">
    <div class="hdrs">${pics.map((p, k) => `<div class="hdr h${k}">${head(p, o.warn && k === o.warn ? `<span class="warn">${I('warning')}<em>no<br>date<br>set</em></span>` : '')}</div>`).join('')}</div>
    <div class="photo"><div class="strip">${pics.map((p, k) => `<div class="vc" style="left:${k * 174}px">${pic(p)}</div>`).join('')}</div><i class="lip"></i></div>
    <div class="pv l"><div class="pstrip">${pics.map(cell).join('')}</div></div>
    <div class="pv r"><div class="pstrip">${pics.map(cell).join('')}</div></div>
    <i class="chev l">${I('chevron_left')}</i><i class="chev r">${I('chevron_right')}</i>
    <div class="ring">${I('more')}</div>
    ${o.pill ? folderPill('Albums', '…06.12 Neuschwanstein') : ''}
  </div>`;
}

// the rules placing the photos and previews for each data-i, made once
(function viewerRules() {
  let css = '';
  for (let i = 0; i < 12; i++) {
    css += `.stage[data-i="${i}"] .strip{transform:translateX(${-i * 174}px)}`;
    css += `.stage[data-i="${i}"] .pv.l .pstrip{transform:translateX(${-(i - 1) * 100}%)}.stage[data-i="${i}"] .pv.r .pstrip{transform:translateX(${-(i + 1) * 100}%)}`;
    css += `.stage[data-i="${i}"] .hdr.h${i}{opacity:1}`;
  }
  css += `.stage[data-i="0"] .pv.l,.stage[data-i="0"] .chev.l{opacity:0}`;
  document.head.insertAdjacentHTML('beforeend', `<style>${css}</style>`);
})();

// the menu, above its button as in the gallery (see activity_main.xml)
const menu = () => `<div class="menu">
  <span class="mb m1">${I('tune')}</span>
  <span class="mp m2"><i>${I('face', 'on')}</i><i>${I('face_sleepy')}</i></span>
  <span class="mp m3">${I('thumb_up', 'tu')}<b>2</b>${I('trash', 'tr')}<b>1</b><i class="dv"></i><em>Apply…</em></span>
  <span class="row m4"><span class="mb rl">${I('rotate_left')}</span><span class="mb ed">${I('open_in')}</span><span class="mb rr">${I('rotate_right')}</span></span>
  <span class="row m5"><span class="mb ey1">${I('eye', 'eye')}${I('eye_off', 'off')}<em>${I('thumb_up')}</em></span><span class="mb ey2">${I('eye')}<em class="tr">${I('trash')}</em></span></span>
  <span class="row m6"><span class="mb im1">${I('immich')}<em>${I('calendar')}</em></span><span class="mb im2">${I('immich')}<em>${I('search')}</em></span><span class="mb inf">${I('info')}</span></span>
</div>`;

// the move window (see MoveActivity): the photo's info on top, the folders at the bottom, the buttons below them
const moveWindow = (cls = '') => `<div class="mv ${cls}">
  <div class="band">${head('castle')}</div>
  <div class="sec" style="top:238px">Matching the date</div><div class="fc" style="top:250px">2024.06.08 Lake Constance</div><div class="fc ns" style="top:270px">2024.06.12 Neuschwanstein</div>
  <div class="sec" style="top:293px">Recent</div><div class="fc" style="top:305px">Hiking</div>
  <div class="bar"><span class="t">Cancel</span><span class="o">Browse</span><span class="fl">New folder in 2024</span></div>
</div>`;

// the marks button (see marks_pill.xml): how many of each kind, then "Apply…" (counts: the numbers it shows, one after another as the stage's
// classes n1, n2…)
const marksPill = (moved = ['3'], deleted = ['1'], cls = '') => `<span class="mpill ${cls}">${I('thumb_up', 'tu')}<b class="cnt">${moved.map((n, k) => `<span class="c${k}">${n}</span>`).join('')}</b>
  ${I('trash', 'tr')}<b class="cnt">${deleted.map((n, k) => `<span class="c${k}">${n}</span>`).join('')}</b><i class="dv"></i><em class="ap">Apply…</em></span>`;

const logoBox = (cls = '') => `<div class="logo ${cls}" style="background-image:url(${LOGO})"></div>`;

// ---- the scenes ----
const SCENES = {
  // the photos of the camera folder go into albums, one into the trash
  intro: () => ({
    html: `<div class="srcbox"><div class="lbl">${I('folder')}<span>Camera</span></div></div>
      ${['castle', 'autumn', 'pocket', 'meadow', 'beach'].map((p, k) => pic(p, `fp p${k}`, `transform:translate(${-k * 3}px, ${k * 4}px) rotate(${[-6, 4, -2, 7, -4][k]}deg);z-index:${10 - k}`)).join('')}
      ${[['2024.06.12', 'Neuschwanstein'], ['2023.10.13', 'Allgäu'], ['2024.08.03', 'Lake Garda']].map(([d, e], k) => `<div class="alb a${k}">${I('folder')}<span><small>${d}</small>${e}</span><i class="slot"></i></div>`).join('')}
      <div class="bin">${I('trash')}</div>`,
    steps: [[600, 'a'], [1400, 'b'], [2200, 'c'], [3000, 'd'], [3800, 'e']], frames: [0, 5], loop: 6200,
  }),
  // marks first, then all at once; the trash keeps them 30 days
  safe: () => ({
    html: `${[['castle', 'thumb'], ['pocket', 'trash'], ['lake', 'thumb']].map(([p, b], k) => `<div class="card c${k}">${pic(p)}${badge(b)}</div>`).join('')}
      <div class="pillwrap">${marksPill(['0', '1', '1', '2'], ['0', '0', '1', '1'])}${finger()}</div>
      <div class="dest album">${I('folder')}<span>2024.06.12<br>Neuschwanstein</span></div>
      <div class="dest bin">${I('trash')}<span class="days">30</span></div>`,
    steps: [[500, 'n1'], [1200, 'n2'], [1900, 'n3'], [2700, 'fin'], [3100, 'tap'], [3500, 'go'], [4300, 'land']], frames: [3, 7], loop: 6800,
  }),
  // the question for access to all files, and the switch in Android's settings
  access: () => ({
    html: phone(`<div class="dim">${viewer({ pics: ['castle'] })}</div>
      <div class="dlg"><b>Allow access to all files</b><p>Make Memories needs it to show, move and delete your photos and videos.</p><div class="btns"><span>Close app</span><span class="ok">Allow</span></div></div>
      <div class="sys"><div class="st">All files access</div><div class="app">${logoBox()}<span>make memories</span></div>
        <div class="sw"><span>Allow access to manage all files</span><i class="tg"></i></div></div>${finger()}`),
    steps: [[600, 'a'], [1300, 'b'], [1800, 'c'], [2700, 'd'], [3300, 'e'], [3500, 'on']], frames: [1, 6], loop: 5600,
  }),
  // a source folder added in the settings
  sources: () => ({
    html: phone(`<div class="set">
        <div class="h">Folders</div><div class="sec">Source folders</div><div class="hint">Photos are shown from these folders and all their subfolders.</div>
        <div class="grp">Phone</div><div class="r r1"><span>DCIM/Camera</span><i>Edit</i><i>Remove</i></div><div class="r r2"><span>Pictures/Holiday</span><i>Edit</i><i>Remove</i></div>
        <div class="add">Add folder</div>
        <div class="sec s2">Destination folders</div><div class="hint h2">Photos are moved into these, as &lt;year&gt;/&lt;yyyy.MM.dd event&gt;.</div><div class="grp g2">Phone</div><div class="r r3"><span>Albums<br><small>Pictures/Albums</small></span><i>Edit</i><i>Remove</i></div>
      </div>
      <div class="pick"><div class="up">Up</div>
        ${[['Holiday', 'meadow', 'beach'], ['Screenshots', 'city', 'snow'], ['WhatsApp Images', 'autumn', 'lake']].map(([n, a, b], k) => `<div class="fr fr${k}">${pic(a)}${pic(b)}<span>${n}</span></div>`).join('')}
        <div class="cur"><span class="c0">Pictures</span><span class="c1">Holiday</span></div><div class="thumbs">${['meadow', 'beach', 'castle', 'lake', 'autumn'].map(p => pic(p)).join('')}</div>
        <div class="pb"><span>Cancel</span><span class="use">Use this folder</span></div></div>${finger()}`),
    steps: [[500, 'a'], [1000, 'b'], [1400, 'c'], [2200, 'd'], [2500, 'e'], [3300, 'f'], [3600, 'g'], [4000, 'h']], frames: [1, 5, 8], loop: 6000,
  }),
  // the albums: year folders, event folders, a photo going into one
  tree: () => ({
    html: `<div class="tree">
      <div class="tr t0">${I('folder')}<b>Albums</b></div>
      <div class="tr t1 d1">${I('folder')}<span>2023</span><em class="tag y">${L('year')}</em></div>
      <div class="tr t2 d2">${I('folder')}<span><u>2023.10.13</u> Allgäu</span></div>
      <div class="tr t3 d1">${I('folder')}<span>2024</span></div>
      <div class="tr t4 d2">${I('folder')}<span><u>2024.06.08</u> Lake Constance</span></div>
      <div class="tr t5 d2">${I('folder')}<span><u>2024.06.12</u> Neuschwanstein</span><em class="tag e">${L('dateEvent')}</em></div>
      </div>${pic('castle', 'fly')}`,
    steps: [[300, 'a'], [600, 'b'], [900, 'c'], [1200, 'd'], [1500, 'e'], [1800, 'f'], [2600, 'g'], [3400, 'h']], loop: 5600,
  }),
  // a share on a NAS: added first, then its folders can be picked
  shares: () => ({
    html: `<div class="nas"><div class="box"><i></i><i></i><i></i><b></b></div><div class="wire"><s></s><s></s><s></s></div><div class="ph">${I('folder')}</div></div>
      <div class="smb"><b>Add SMB share</b>${[['Server', 'nas.local'], ['Share', 'photos'], ['User', 'anna'], ['Password', '••••••••']].map(([l, v], k) => `<div class="fd d${k}"><small>${l}</small><span>${v}</span></div>`).join('')}
        <div class="ok">${I('check')}<span>anna @ nas.local/photos</span></div></div>
      <div class="then">${I('folder')}<span>Source folders</span><em>photos/Camera</em></div>`,
    steps: [[400, 'a'], [900, 'b'], [1400, 'c'], [1900, 'd'], [2600, 'e'], [3400, 'f']], loop: 5600,
  }),
  // the start screen: years switched off and on, a source opened
  start: () => ({
    html: phone(`<div class="ss">${logoBox()}<span class="setb">${I('tune')}</span>
      <div class="hd">These can make memories</div>
      <div class="chips"><span class="ch on">${I('check')}All</span><span class="ch on y23">${I('check')}2023</span><span class="ch on">${I('check')}2024</span></div>
      <div class="row r1"><div class="ts">${['castle', 'lake', 'autumn', 'meadow', 'castle', 'lake'].map(p => pic(p)).join('')}</div><span class="nm"><b>Camera</b><small>Phone/DCIM/Camera</small></span>${I('refresh', 'rf')}<span class="cn"><b><i class="k0">5</i><i class="k1">3</i></b>${I('picture')}</span></div>
      <div class="row r2"><div class="ts">${['beach', 'snow', 'beach', 'snow'].map(p => pic(p)).join('')}</div><span class="nm"><b>Holiday</b><small>Phone/Pictures/Holiday</small></span>${I('refresh', 'rf')}<span class="cn"><b>3</b>${I('picture')}</span></div>
      </div><div class="open">${viewer({ pics: ['castle', 'lake'] })}</div>${finger()}`),
    i: 0,
    steps: [[500, 'a'], [900, 'b'], [1900, 'c'], [2300, 'd'], [3200, 'e'], [3600, 'f'], [4000, 'g']], frames: [2, 5, 6], loop: 6200,
  }),
  // what is where in the gallery, numbered
  anatomy: () => ({
    html: phone(viewer({ pill: true, marks: { 0: 'thumb' } }) + [[1, 126, 17], [2, 116, 31], [3, 150, 44], [4, 27, 308], [5, 105, 328], [6, 6, 320], [7, 168, 320]]
      .map(([n, x, y]) => `<i class="num n${n}" style="left:${x}px;top:${y}px">${n}</i>`).join(''), 'left') +
      `<ol class="legend">${['folderFile', 'dateSource', 'place', 'suggested', 'menu', 'previous', 'next'].map((k, n) => `<li class="n${n + 1}"><i>${n + 1}</i>${L(k)}</li>`).join('')}</ol>`,
    i: 1,
    steps: [[300, 'a'], [800, 'b'], [1300, 'c'], [1800, 'd'], [2300, 'e'], [2800, 'f'], [3300, 'g']], loop: 7000,
  }),
  // A wide photo lies sideways, as large as it gets; turning the phone, it reads upright. The line marks its top edge either way.
  sideways: () => ({
    html: phone(viewer({ pics: ['castle', 'lake', 'autumn'] })) + `<span class="tl">${L('topEdge')}</span>`,
    i: 1,
    steps: [[1300, 'a']], frames: [0, 1],
  }),
  // a tap on the right: the next one; on the left: back
  tap: () => ({
    html: phone(viewer() + `<i class="half r"></i><i class="half l"></i>` + finger()),
    i: 1,
    steps: [[500, 'a'], [900, 'b'], [1000, 2], [1900, 'c'], [2000, 3], [2900, 'd'], [3300, 'e'], [3400, 2], [4300, 'f'], [4400, 1]], frames: [1, 3], loop: 5600,
  }),
  // holding the right side: through them fast
  hold: () => {
    const pics = ['lake', 'castle', 'autumn', 'meadow', 'beach', 'city', 'snow', 'lake', 'castle', 'autumn', 'meadow'];
    return {
      html: phone(viewer({ pics }) + finger() + `<span class="speed">${I('chevron_right')}${I('chevron_right')}${I('chevron_right')}</span>`),
      i: 1,
      steps: [[500, 'a'], [900, 'b'], ...[2, 3, 4, 5, 6, 7, 8, 9].map((n, k) => [1200 + k * 260, n]), [3500, 'c']], frames: [2, 11], loop: 5200,
    };
  },
  // two fingers zooming in, the button bringing the whole photo back
  zoom: () => ({
    html: phone(viewer() + `<span class="zr">${I('zoom_reset')}</span>` + finger('f1') + finger('f2')),
    i: 1,
    steps: [[500, 'a'], [1000, 'b'], [2200, 'c'], [2700, 'd'], [3100, 'e'], [3300, 'f']], frames: [2, 4, 6], loop: 5200, glide: { b: 1000 },
  }),
  // swiping up: the move window, a folder that matches the date, marked, on to the next
  swipeUp: () => ({
    html: phone(viewer() + `<span class="swi up">${I('arrow_forward')}</span>` + moveWindow() + finger()),
    i: 1,
    steps: [[400, 'a'], [800, 'b'], [1300, 'c'], [1600, 'd'], [2600, 'e'], [3000, 'f'], [3400, 'g'], [3800, 2]], frames: [2, 6, 8], loop: 6200, glide: { b: 500 },
  }),
  // a new folder: date and place filled in, the event typed
  newFolder: () => ({
    html: phone(moveWindow('shown') + `<div class="scrim"></div><div class="nf"><b>New folder</b><small>In the 2024 folder</small>
      <div class="in"><span>2024.06.12 </span><span class="sel">Schwangau</span><span class="typed">Neuschwanstein</span><i class="caret"></i></div>
      <div class="btns"><span>Cancel</span><span class="ok">Move</span></div></div>
      <div class="kb">${[10, 9, 7].map(n => `<div>${'<i></i>'.repeat(n)}</div>`).join('')}<div><i class="sp"></i></div></div>` + finger()),
    steps: [[500, 'a'], [900, 'b'], [1300, 'c'], [2000, 'd'], [3600, 'e'], [4000, 'f'], [4300, 'g']], frames: [2, 4], loop: 6000,
  }),
  // swiping down: marked for deletion, on to the next
  swipeDown: () => ({
    html: phone(viewer({ pics: ['castle', 'pocket', 'lake', 'meadow'] }) + `<span class="swi dn">${I('trash')}</span>` + finger()),
    i: 1,
    steps: [[400, 'a'], [800, 'b'], [1300, 'c'], [1700, 'd'], [1800, 2]], frames: [2, 5], loop: 4600, glide: { b: 500 },
  }),
  // the button for the folder: one tap marks it, on to the next
  pill: () => ({
    html: phone(viewer({ pics: ['lake', 'castle', 'meadow', 'castle', 'autumn'], pill: true }) + finger()),
    i: 1,
    steps: [[500, 'a'], [1000, 'b'], [1500, 2], [1600, 'c'], [2400, 'd'], [2900, 3], [3000, 'e']], frames: [2, 4], loop: 5400,
  }),
  // pulling the button up: the other folders
  pull: () => ({
    html: phone(viewer({ pics: ['lake', 'castle', 'meadow'], pill: true }) +
      `<div class="fl">${[['Albums', '…06.12 Neuschwanstein'], ['Albums', '…06.08 Lake Constance'], ['Albums', '2024 Mixed'], ['Albums', 'Hiking'], ['Albums', '…05.01 Rome']]
        .map(([r, f], k) => folderPill(r, f, `p${k}`)).join('')}</div>` + finger()),
    i: 1,
    steps: [[400, 'a'], [800, 'b'], [1800, 'c'], [2400, 'd'], [2800, 'e'], [3200, 'f'], [3300, 2]], frames: [2, 5, 7], loop: 5600, glide: { b: 600 },
  }),
  // the marks on the previews, and the eyes hiding and showing them
  badges: () => ({
    html: `<div class="film">${[['castle', 'thumb'], ['pocket', 'trash'], ['lake', ''], ['meadow', 'thumb'], ['autumn', '']].map(([p, b], k) => `<div class="fm k${k} ${b}">${pic(p)}${b ? badge(b) : ''}</div>`).join('')}</div>
      <div class="eyes"><span class="mb ey1">${I('eye', 'eye')}${I('eye_off', 'off')}<em>${I('thumb_up')}</em></span><span class="mb ey2">${I('eye')}<em class="tr">${I('trash')}</em></span></div>
      <div class="eyl">${L('eyes')}</div>${finger()}`,
    steps: [[300, 'a'], [700, 'b'], [1100, 'c'], [1900, 'd'], [2300, 'e'], [3600, 'f'], [4000, 'g']], frames: [2, 4], loop: 5600,
  }),
  // the marks button counting, and where it is
  marks: () => ({
    html: `${['castle', 'pocket', 'lake', 'meadow'].map((p, k) => `<div class="card c${k}">${pic(p)}<span class="fly">${badge(k === 1 ? 'trash' : 'thumb')}</span></div>`).join('')}
      <div class="bigpill">${marksPill(['0', '1', '1', '2', '3'], ['0', '0', '1', '1', '1'])}</div>
      <div class="where w1"><div class="mini m">${I('more')}</div><span>${L('inMenu')}</span></div>
      <div class="where w2"><div class="mini s">${logoBox()}</div><span>${L('onStart')}</span></div>
      <div class="one">${L('oneButton')}</div>
      <div class="mlist"><b>Marked (4)</b>${[['castle', 'Albums/2024/2024.06.12 Neuschwanstein', ''], ['meadow', 'Albums/2024/2024.06.12 Neuschwanstein', ''], ['pocket', '', 't']]
        .map(([p, t, k]) => `<div class="lr">${pic(p)}<span>${t}</span><i>${I('undo')}</i><i class="k ${k}">${I(k ? 'trash' : 'thumb_up')}</i></div>`).join('')}
        <div class="bb"><span>Back</span><span>Undo all</span><span class="ap">Apply all</span></div></div>${finger()}`,
    steps: [[400, 'a'], [900, 'n1'], [1100, 'b'], [1600, 'n2'], [1800, 'c'], [2300, 'n3'], [2500, 'd'], [3000, 'n4'], [3500, 'e'], [4400, 'f'], [5000, 'g'], [5300, 'h']], frames: [9, 12], loop: 8000,
  }),
  // the marked photos: one undone, then all applied
  shovel: () => ({
    html: phone(`<div class="sv"><div class="tt"><span class="t0">Marked (4)</span><span class="t1">Marked (3)</span></div>
      ${[['castle', 'Albums/2024/2024.06.12<br>Neuschwanstein', 'thumb'], ['meadow', 'Albums/2024/2024.06.12<br>Neuschwanstein', 'thumb'], ['autumn', 'Albums/2023/2023.10.13<br>Allgäu', 'thumb'], ['pocket', '', 'trash']]
        .map(([p, t, b], k) => `<div class="sr s${k}">${pic(p)}<span>${t}</span><i class="u">${I('undo')}</i><i class="k ${b}">${I(b === 'trash' ? 'trash' : 'thumb_up')}</i></div>`).join('')}
      <div class="prog"><b>Applying 2: 20240612_142010.jpg</b><small>It goes on when you leave the app.</small><i><s></s></i></div>
      <div class="bb"><span>Back</span><span>Undo all</span><span class="ap">Apply all</span></div></div>` + finger()),
    steps: [[500, 'a'], [900, 'b'], [1300, 'c'], [2100, 'd'], [2500, 'e'], [2700, 'f'], [3200, 'g'], [3700, 'h'], [4200, 'i']], frames: [3, 6, 9], loop: 6200,
  }),
  // a name taken in the folder: both side by side, what to keep
  clash: () => ({
    html: `<div class="cl"><b>20240612_113045.jpg is already in 2024.06.12 Neuschwanstein</b>
      <div class="two"><div class="side s0">${pic('castle')}<small>From Camera</small><small>2024.06.12 11:30<br>4032 × 3024</small></div>
        <div class="side s1">${pic('castle', 'other')}<small>In 2024.06.12 Neuschwanstein</small><small>2024.06.12 11:30<br>1600 × 1200</small></div></div>
      <div class="opt o0"><b>Keep both</b><small>this one as 20240612_113045 (1).jpg</small></div>
      <div class="opt o1"><b>Keep only the one in 2024.06.12 Neuschwanstein</b><small>this one goes to the trash</small></div>
      <div class="opt o2"><b>Keep only this one</b><small>the one in 2024.06.12 Neuschwanstein goes to the trash</small></div>
      <div class="same">${I('check')}<span>${L('sameBytes')}</span></div></div>` + finger(),
    steps: [[500, 'a'], [1200, 'b'], [1900, 'c'], [2500, 'd'], [2900, 'e']], loop: 5400,
  }),
  // the trash in the settings: one put back
  trash: () => ({
    html: phone(`<div class="tv"><div class="h">Trash</div><div class="sum">3 kept for 30 days after they were deleted, then deleted for good. Each goes back to where it was.</div>
      ${[['pocket', '20240612_113102.jpg', 'Phone/DCIM/Camera', '2026.12.13 20:15'], ['city', '20241231_235912.jpg', 'Phone/DCIM/Camera', '2026.12.13 20:15'], ['snow', '20250201_111502.jpg', 'Phone/Pictures/Holiday', '2026.12.02 09:41']]
        .map(([p, n, w, d], k) => `<div class="tr r${k}">${pic(p)}<span>${n}<small>${w}<br>deleted ${d}</small></span><i>${I('replay')}</i></div>`).join('')}
      <div class="bb"><span>Back</span><span>Empty</span></div><div class="toast">20241231_235912.jpg is back in Phone/DCIM/Camera</div></div>` + finger()),
    steps: [[600, 'a'], [1100, 'b'], [1400, 'c'], [2000, 'd'], [3800, 'e']], frames: [4], loop: 5400,
  }),
  // the menu, each row explained
  menu: () => ({
    html: phone(viewer() + menu() + finger(), 'right') +
      `<div class="mlab">${['settings', 'turnWith', 'marksBtn', 'turnEdit', 'showHide', 'immichInfo'].map((k, n) => `<span class="ml l${n + 1}">${L(k)}</span>`).join('')}</div>`,
    i: 1,
    steps: [[400, 'a'], [800, 'b'], [900, 'o1'], [1250, 'o2'], [1600, 'o3'], [1950, 'o4'], [2300, 'o5'], [2650, 'o6'], [3300, 'end']], loop: 7200,
  }),
  // Which side is up: a photo saved lying (its top to the left) shows upright all the same, as it is wide and so shown sideways (see
  // sideways), but its line is on the side, and other apps show it lying. Turned right, it is shown just as before: only the line moves
  // to the top, and other apps show it upright.
  rotate: () => ({
    html: phone(viewer({ pics: ['lake', 'castle', 'autumn'] }) + menu() + finger()) +
      `<div class="oth"><div class="ot">${pic('castle')}</div><span>${L('otherApps')}</span></div><div class="lossless">${I('check')}<span>JPEG · HEIC · MP4</span></div>`,
    i: 1,
    steps: [[500, 'a'], [1100, 'b'], [1500, 'c'], [2800, 'd']], frames: [0, 4],
  }),
  // the photo info: everything about it, rename, edit the date
  info: () => ({
    html: phone(viewer() + `<div class="pop"><div class="pn"><b>20240612_113045.jpg</b><small>Phone/DCIM/Camera</small></div>
      <div class="pp">Schwangau · Hohenschwangau</div>
      <div class="pd"><small>Taken (EXIF), In file name</small><b>2024.06.12 11:30</b><small>File modified</small><b>+2 days</b><small>GPS</small><b>-2 hours</b></div>
      <div class="px"><span>Pixel 6a</span><span>4032 × 3024 · 3.1 MB</span><span>ISO 50 · f/1.7 · 1/1200 s</span><span>47.5576, 10.7498</span></div>
      <div class="pb"><span class="rn">Rename</span><span>Edit date</span></div></div>` + finger()),
    i: 1,
    steps: [[400, 'a'], [800, 'b'], [1100, 'c'], [2600, 'd'], [3000, 'e']], frames: [5], loop: 5400,
  }),
  // no date: one from its name
  noDate: () => ({
    html: phone(viewer({ pics: ['lake', 'scan', 'autumn'], warn: 1 }) + `<div class="hdr fixed">${head('scan').replace('2019.07.16 18:22', '2019.07.14 00:00').replace('File modified', 'Taken (EXIF)')}</div>
      <div class="scrim"></div><div class="cd"><b>Set a date first</b>
      <div class="o o0">2019.07.14 00:00<small>file name</small></div><div class="o">2019.07.16 18:22<small>file modified/created</small></div><div class="o">Pick a date and time…</div></div>` + finger()),
    i: 1,
    steps: [[500, 'a'], [900, 'b'], [1300, 'c'], [2300, 'd'], [2700, 'e'], [3000, 'f']], frames: [4, 6], loop: 5200,
  }),
  // a photo earlier than its event folder
  dates: () => ({
    html: `<div class="cd big"><b>Earlier than the folder</b><p>This photo is from 2024.06.10, 2 days before 2024.06.12 Neuschwanstein. The folder date is the day the event started.</p>
      <div class="o o0">Rename the folder to 2024.06.10 Neuschwanstein</div><div class="o">Change the photo's date to 2024.06.12 09:12</div><div class="o">Move it to 2024.06.12 Neuschwanstein as it is</div></div>
      <div class="dfold">${I('folder')}<span><i class="d0">2024.06.12</i><i class="d1">2024.06.10</i> Neuschwanstein</span>${pic('lake', 'in')}</div>` + finger(),
    steps: [[500, 'a'], [1400, 'b'], [1800, 'c'], [2200, 'd'], [2700, 'e']], loop: 5200,
  }),
  // edited in another app, picked up after
  editApp: () => ({
    html: phone(viewer() + menu() + `<div class="share"><b>Open with</b><div class="apps">${[['#6aa6dc', 'Gallery'], ['#e9a35a', 'Editor'], ['#9c7bd6', 'Markup']].map(([c, n], k) => `<span class="ap a${k}"><i style="background:${c}">${I(k === 1 ? 'edit' : 'picture')}</i>${n}</span>`).join('')}</div></div>
      <div class="edscr"><div class="eph">${pic('castle')}</div><div class="sl"><i></i><b></b></div><span class="dn">${I('check')}</span></div>` + finger()),
    i: 1,
    steps: [[400, 'a'], [700, 'b'], [1200, 'c'], [1600, 'd'], [2000, 'e'], [2300, 'f'], [3300, 'g'], [3600, 'h']], frames: [4, 7, 8], loop: 5800, glide: { g: 1000 },
  }),
  // lying on a cheek: turned with the phone the photo lies sideways for the eyes; with the sleepy face it stays upright for them
  cheek: () => ({
    html: [['face', 'sitting'], ['face_sleepy', 'lying']].map(([f, c], k) => `<div class="pair p${k}">${k ? '<div class="pillow"></div>' : ''}<div class="head">${I(f)}</div>
      <div class="mph"><div class="tw">${pic('castle')}</div></div>${k ? `<span class="ok no">${I('close')}</span><span class="ok yes">${I('check')}</span>` : ''}<span class="cap">${L(c)}</span></div>`).join('') +
      `<span class="mp faces"><i class="fa">${I('face')}</i><i class="fb">${I('face_sleepy')}</i></span>`,
    steps: [[700, 'a'], [2300, 'b']], frames: [1, 2], loop: 5200,
  }),
  // connecting Immich: its address and a key for each person, tested
  connect: () => ({
    html: phone(`<div class="im"><div class="h">Immich</div><div class="sec">Connection</div>
      <div class="fld"><small>Immich address, e.g. http://192.168.1.10:2283</small><span class="ty">http://192.168.1.10:2283</span></div>
      ${['Anna', 'Ben'].map((n, k) => `<div class="key k${k}">${I('check')}<b>${n}</b><small>asset.read · album.create · …</small></div>`).join('')}
      <div class="save">Save and test</div><div class="spin"></div></div>${finger()}`) + `<div class="ilogo">${I('immich')}</div>`,
    steps: [[300, 'a'], [1500, 'b'], [1900, 'c'], [2400, 'd'], [2900, 'e']], loop: 5400,
  }),
  // the sync: one button, its steps one after the other
  sync: () => ({
    html: phone(`<div class="note">${I('immich')}<span><b>Syncing with Immich</b><small class="s0">1 of 4 · Rescan the libraries</small></span></div>
      <div class="im"><div class="h">Settings</div><div class="sec">Immich</div><div class="sb"><span class="go">Sync with Immich</span><span class="st">Stop</span></div><i class="bar"><s></s></i>
      ${[['Rescan', 'Rescan the libraries'], ['Descriptions', '“Family/2024/2024.05.01 Rome (Pixel 6a)”'], ['Albums', 'an album for each event folder'], ['Photos added last', 'for the widget']]
        .map(([t, d], k) => `<div class="sp k${k}">${I('check')}<span><b>${t}</b><small>${d}</small></span></div>`).join('')}</div>${finger()}`),
    steps: [[400, 'a'], [800, 'b'], [1300, 'c'], [2000, 'd'], [2700, 'e'], [3400, 'f'], [4100, 'g']], frames: [6, 7], loop: 6200,
  }),
  // a folder and its album, kept in step
  albums: () => ({
    html: `<div class="fold">${I('folder')}<b><i class="d0">2024.06.12</i><i class="d1">2024.06.10</i> Neuschwanstein</b><div class="th">${pic('castle')}${pic('meadow')}${pic('lake', 'n')}</div></div>
      <div class="link"><s></s><s></s><s></s></div>
      <div class="albm">${I('immich')}<b><i class="d0">2024.06.12</i><i class="d1">2024.06.10</i> Neuschwanstein</b><div class="th">${pic('castle')}${pic('meadow')}${pic('lake', 'n')}</div>
        <small>Kept in sync with the folder Family/2024/…</small></div>`,
    steps: [[600, 'a'], [1300, 'b'], [2600, 'c'], [3300, 'd']], loop: 5400,
  }),
  // from a photo into Immich: its timeline, or similar photos
  jump: () => ({
    html: phone(viewer() + menu() + finger(), 'small') + `<div class="browser"><div class="url">${I('immich')}<span>immich.local</span></div>
      <div class="tl"><small>Wed, Jun 12, 2024</small><div class="grid">${['lake', 'meadow', 'castle', 'castle', 'meadow', 'pocket'].map((p, k) => pic(p, k === 2 ? 'hit' : '')).join('')}</div></div>
      <div class="sim"><small>Similar</small><div class="grid">${['castle', 'castle', 'castle', 'snow', 'castle', 'lake'].map(p => pic(p)).join('')}</div></div></div>`,
    i: 1,
    steps: [[300, 'a'], [600, 'b'], [1000, 'c'], [1200, 'd'], [2800, 'e'], [3100, 'f'], [3300, 'g']], frames: [3, 7], loop: 5800,
  }),
  // the memories widget on the home screen
  widget: () => ({
    html: phone(`<div class="home"><div class="clock">9:41</div><div class="wd">
      <div class="wp">${pic('autumn', 'w0')}${pic('lake', 'w1')}${pic('beach', 'w2')}</div>
      <div class="wt"><span class="t0"><b>3 years ago</b><small>2023.10.13 Allgäu</small></span><span class="t1"><b>2 years ago</b><small>2024.06.08 Lake Constance</small></span><span class="t2"><b>2 years ago</b><small>2024.08.03 Lake Garda</small></span></div>
      <span class="wc">${I('slideshow')}${I('timeline')}</span><i class="wa l">${I('chevron_left')}</i><i class="wa r">${I('chevron_right')}</i></div>
      <div class="dock">${['#e9c46a', '#8fb0e0', '#ee9a6c', '#7fc4b0'].map(c => `<i style="background:${c}"></i>`).join('')}</div></div><div class="off"></div>${finger()}`),
    steps: [[900, 'a'], [1500, 'b'], [2700, 'c'], [3100, 'd'], [3300, 'e']], frames: [2, 5], loop: 5600,
  }),
  // the themes, one after another
  themes: () => {
    const th = THEMES.length ? THEMES : [{ name: 'Moss', accent: '#9CC08A', secondary: '#9CC08A', highlight: '#9CC08A', surface: '#121713', raised: '#1C231D' }];
    const set = t => s => { for (const [k, v] of Object.entries({ '--ta': t.accent, '--ts': t.secondary, '--th': t.highlight, '--tf': t.surface, '--tr': t.raised })) s.style.setProperty(k, v); s.querySelector('.tname').textContent = t.name; };
    return {
      html: phone(`<div class="ss">${logoBox()}<span class="setb">${I('tune')}</span><div class="hd">These can make memories</div>
        <div class="row r1"><span class="nm"><b>Camera</b><small>Phone/DCIM/Camera</small></span>${I('refresh', 'rf')}<span class="cn"><b>5</b>${I('picture')}</span></div>
        <div class="row r2"><span class="nm"><b>Holiday</b><small>Phone/Pictures/Holiday</small></span>${I('refresh', 'rf')}<span class="cn"><b>3</b>${I('picture')}</span></div>
        <div class="bar"><i></i></div></div>`) + `<div class="tname"></div>`,
      reset: set(th[0]),
      steps: th.slice(1).map((t, k) => [(k + 1) * 900, set(t)]), loop: th.length * 900 + 600,
      frames: [...new Set([0, Math.floor((th.length - 1) / 2), th.length - 1])],
    };
  },
  // the end: the logo and flowers
  done: () => ({
    html: `${logoBox('hero')}${Array.from({ length: 14 }, (_, k) => `<i class="petal" style="--a:${k * 360 / 14}deg;--d:${(k % 4) * 60}ms;--c:${['#ef8a5b', '#f5b3c3', '#fff1c2', '#9cc08a', '#8fb0e0'][k % 5]}"></i>`).join('')}`,
    steps: [[200, 'a']], loop: 4000,
  }),
};

// Shows a scene on the stage and plays it once, then lays out its frames (see above); returns what stops it
function playScene(stage, name) {
  const def = SCENES[name]();
  stage.className = `stage sc-${name}`;
  stage.innerHTML = def.html;
  let timers = [];
  const added = new Set();
  // The fingers as the stage's classes put them: where, and whether they show. A finger never slides over to where it taps: it lifts
  // off, comes down there, presses. Only in a gesture (def.glide: the steps that move it along the screen, and in how many ms) it moves
  // with the CSS, and it is read again at the next step, once there.
  const fingers = [...stage.querySelectorAll('.fg')];
  const where = new Map();
  const read = f => { const s = getComputedStyle(f); return { x: s.getPropertyValue('--x').trim(), y: s.getPropertyValue('--y').trim(), on: +s.opacity > .5 }; };
  const at = p => `${p.x} ${p.y}`;
  const settle = f => { f.style.transition = 'none'; where.set(f, read(f)); };
  const land = (f, a, b) => {
    if (!a.on && b.on) f.animate([{ opacity: 0, scale: 1.8 }, { opacity: 1, scale: 1 }], { duration: 280, easing: 'cubic-bezier(.2, .7, .3, 1)' });
    else if (a.on && !b.on) f.animate([{ opacity: 1, scale: 1, translate: at(a) }, { opacity: 0, scale: 1.7, translate: at(a) }], { duration: 260, easing: 'ease-in' });
    else if (a.on && b.on && (a.x !== b.x || a.y !== b.y)) f.animate([
      { opacity: 1, scale: 1, translate: at(a) },
      { opacity: 0, scale: 1.7, translate: at(a), offset: .42 },
      { opacity: 0, scale: 1.8, translate: at(b), offset: .5 },
      { opacity: 1, scale: 1, translate: at(b) }], { duration: 520, easing: 'ease-in-out' });
  };
  const step = what => {
    for (const f of fingers) if (!where.get(f)) settle(f);
    const glide = typeof what === 'string' && def.glide?.[what];
    if (glide) for (const f of fingers) f.style.transition = `--x ${glide}ms cubic-bezier(.45, 0, .2, 1), --y ${glide}ms cubic-bezier(.45, 0, .2, 1)`;
    if (typeof what === 'string') for (const c of what.split(' ')) { stage.classList.add(c); added.add(c); }
    else if (typeof what === 'number') stage.dataset.i = what;
    else what(stage);
    for (const f of fingers) {
      if (glide) { where.set(f, null); continue; }
      const now = read(f);
      land(f, where.get(f), now);
      where.set(f, now);
    }
  };
  const reset = () => {
    stage.classList.add('snap');
    added.forEach(c => stage.classList.remove(c));
    added.clear();
    if (def.i !== undefined) stage.dataset.i = def.i;
    if (def.reset) def.reset(stage);
    void stage.offsetWidth;
    stage.classList.remove('snap');
    for (const f of fingers) {
      f.getAnimations().forEach(a => { if (!(a instanceof CSSAnimation) && !(a instanceof CSSTransition)) a.cancel(); });
      settle(f);
    }
  };
  const box = stage.parentElement;
  const play = () => {
    timers = [];
    box.querySelector('.board')?.remove();
    stage.style.display = '';
    reset();
    for (const [ms, what] of def.steps) timers.push(setTimeout(() => step(what), ms));
    const end = Math.max(0, ...def.steps.map(([ms]) => ms)) + 1100;
    if (def.frames) timers.push(setTimeout(() => board(box, stage, name, def.frames), end));
    else timers.push(setTimeout(() => box.classList.add('again'), end));
  };
  box.onclick = () => { if (box.classList.contains('again')) { box.classList.remove('again'); timers.forEach(clearTimeout); play(); } };
  play();
  return () => timers.forEach(clearTimeout);
}

// The screens a scene went through, still, side by side (in rows when that leaves them bigger), numbered: each a stage of its own, as it was
// after so many of its steps, without moving (snap). In place of the stage; a tap on them plays it again (see playScene).
function board(box, stage, name, frames) {
  const b = document.createElement('div');
  b.className = 'board';
  frames.forEach((n, k) => {
    const def = SCENES[name]();
    const f = document.createElement('div');
    f.className = 'frame';
    const s = document.createElement('div');
    s.className = `stage sc-${name} snap`;
    s.innerHTML = def.html;
    if (def.i !== undefined) s.dataset.i = def.i;
    def.reset?.(s);
    for (const [, what] of def.steps.slice(0, n)) {
      if (typeof what === 'string') s.classList.add(...what.split(' '));
      else if (typeof what === 'number') s.dataset.i = what;
      else what(s);
    }
    f.appendChild(s);
    if (frames.length > 1) f.insertAdjacentHTML('beforeend', `<i class="fn">${k + 1}</i>`);
    b.appendChild(f);
  });
  stage.style.display = 'none';
  box.appendChild(b);
  box.classList.add('again');
  fit(box);
}

// The stage as big as the room around it allows
function fit(box) {
  const stage = box.querySelector('.stage');
  if (!stage) return;
  const k = Math.min(box.clientWidth / 320, box.clientHeight / 380, 1.7);
  stage.style.setProperty('--k', k.toFixed(3));
  const b = box.querySelector('.board');
  if (!b) return;
  // the frames in one row or two, whichever leaves them bigger, with a gap between them
  const n = b.children.length, gap = 10, w = box.clientWidth, h = box.clientHeight;
  let best = 0;
  for (const rows of [1, 2]) {
    if (rows > n) break;
    const cols = Math.ceil(n / rows);
    best = Math.max(best, Math.min((w - (cols - 1) * gap) / (cols * 320), (h - (rows - 1) * gap) / (rows * 380), 1.7));
  }
  b.style.gap = `${gap}px`;
  for (const f of b.children) {
    f.style.width = `${320 * best}px`;
    f.style.height = `${380 * best}px`;
    f.style.setProperty('--k', best.toFixed(3));
  }
}
