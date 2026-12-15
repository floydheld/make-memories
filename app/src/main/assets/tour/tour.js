'use strict';
// The tour: the language page, the contents, and the chapters' steps, one after another (see text.js for them, scenes.js for their pictures).
// It hears the app through MM (see TourActivity.Bridge); without it (the page looked at elsewhere) it shows itself as on a first start.

const MM = window.MM;
const CFG = MM ? JSON.parse(MM.config()) : { language: '', system: (navigator.language || 'en').slice(0, 2), first: true, mandatory: false, at: '', fontScale: 1, colors: null, themes: [] };
const LOGO = MM ? MM.logo() : '';
const THEMES = CFG.themes || [];

let lang = LANGS.includes(CFG.language) ? CFG.language : '';
const tx = () => T[lang || 'en'];
// a label in a picture, in the reader's language
const L = k => tx().fig[k] ?? T.en.fig[k] ?? k;

(function colors() {
  const root = document.documentElement.style;
  const c = CFG.colors;
  if (c) for (const [k, v] of Object.entries({ accent: c.accent, 'on-accent': c.onAccent, secondary: c.secondary, surface: c.surface, on: c.onSurface, muted: c.muted,
    outline: c.outline, raised: c.raised, highlight: c.highlight, trash: c.trash, moved: c.moved })) root.setProperty('--' + k, v);
  root.setProperty('--fs', Math.min(Math.max(CFG.fontScale || 1, .85), 1.3));
})();

// a text with the app's own labels ([[…]]) as chips
const fmt = s => esc(s).replace(/\[\[(.+?)\]\]/g, '<span class="ui">$1</span>');

const app = document.getElementById('app');
// where the reader is: the view ("lang", "contents", "step"), the chapter and the step in it (0: its cover, then its scenes)
let view = 'lang', ch = 0, st = 0;
// the language page was opened from here, to go back to
let langFrom = null;
// stops the scene playing
let stopScene = () => {};
const seen = new Set(JSON.parse(localStorage.getItem('seen') || '[]'));

const save = () => { MM?.at(`${view}:${ch}:${st}`); };
const steps = c => 1 + CHAPTERS[c].steps.length;

function show(v) {
  stopScene();
  stopScene = () => {};
  view = v;
  save();
  if (v === 'lang') return showLang();
  if (v === 'contents') return showContents();
  showFrame();
}

// ---- the language page ----
function showLang() {
  const current = lang || (LANGS.includes(CFG.system) ? CFG.system : 'en');
  app.innerHTML = `<div class="view langs">
    <div class="logo" style="background-image:url(${LOGO})"></div>
    <h1>make memories</h1>
    <div class="hello">${LANGS.map((l, k) => `<span class="${k === 0 ? 'on' : ''}">${esc(T[l].ui.tagline)}</span>`).join('')}</div>
    ${LANGS.map((l, k) => `<button class="lang ${l === current ? 'sys' : ''}" data-l="${l}" style="animation-delay:${.15 + k * .07}s">
      <span class="code">${l.toUpperCase()}</span><span><div class="name">${T[l].name}</div><div class="sub">${esc(T[l].ui.chooseLang)}</div></span>${I('chevron_right', 'go')}</button>`).join('')}
  </div>`;
  const hellos = [...app.querySelectorAll('.hello span')];
  let k = 0;
  const turn = setInterval(() => { hellos[k].classList.remove('on'); k = (k + 1) % hellos.length; hellos[k].classList.add('on'); }, 2200);
  stopScene = () => clearInterval(turn);
  for (const b of app.querySelectorAll('.lang')) b.onclick = () => {
    lang = b.dataset.l;
    MM?.setLanguage(lang);
    document.documentElement.lang = lang;
    const back = langFrom;
    langFrom = null;
    if (back === 'step') show('step'); else show('contents');
  };
}

// ---- the contents ----
function showContents() {
  const u = tx().ui;
  app.innerHTML = `<div class="view contents"><div class="scroll">
    <div class="spacer"></div>
    <div class="head"><div class="logo" style="background-image:url(${LOGO})"></div><h1>${esc(u.tour)}</h1>
      <button class="chip lang-chip" aria-label="${esc(u.language)}">${lang.toUpperCase()}</button>${CFG.mandatory ? '' : `<button class="chip round close" aria-label="${esc(u.close)}">${I('close')}</button>`}</div>
    <div class="intro">${esc(u.intro)}</div>
    ${CHAPTERS.map((c, k) => `<button class="chapter ${seen.has(c.id) ? 'seen' : ''}" data-c="${k}" style="animation-delay:${k * .04}s">
      <span class="disc">${I(c.icon)}<span class="n">${seen.has(c.id) ? I('check') : k + 1}</span></span>
      <span><div class="t">${esc(tx().chapters[c.id][0])}</div><div class="s">${esc(tx().chapters[c.id][1])}</div></span>${I('chevron_right', 'go')}</button>`).join('')}
    </div><div class="bottom"><button class="btn fill wide start">${esc(u.start)}${I('arrow_forward')}</button></div></div>`;
  for (const b of app.querySelectorAll('.chapter')) b.onclick = () => { ch = +b.dataset.c; st = 0; show('step'); };
  app.querySelector('.start').onclick = () => { ch = 0; st = 0; show('step'); };
  app.querySelector('.lang-chip').onclick = () => { langFrom = 'contents'; show('lang'); };
  app.querySelector('.close')?.addEventListener('click', () => MM ? MM.close() : null);
  for (const n of app.querySelectorAll('.chapter .n svg')) n.style.cssText = 'width:12px;height:12px';
}

// ---- the steps ----
let deck = null;
function showFrame() {
  const u = tx().ui;
  app.innerHTML = `<div class="view">
    <div class="top"><button class="where"></button><button class="chip lang-chip" aria-label="${esc(u.language)}">${lang.toUpperCase()}</button>
      ${CFG.mandatory ? '' : `<button class="chip round close" aria-label="${esc(u.close)}">${I('close')}</button>`}</div>
    <div class="bars">${CHAPTERS.map(() => '<i></i>').join('')}</div>
    <div class="deck"></div>
    <div class="bottom"><button class="btn text prev">${I('chevron_left')}${esc(u.back)}</button><div class="dots"></div><button class="btn fill next"></button></div></div>`;
  deck = app.querySelector('.deck');
  app.querySelector('.where').onclick = () => show('contents');
  app.querySelector('.lang-chip').onclick = () => { langFrom = 'step'; show('lang'); };
  app.querySelector('.close')?.addEventListener('click', () => MM ? MM.close() : show('contents'));
  app.querySelector('.prev').onclick = prev;
  app.querySelector('.next').onclick = next;
  swipes(deck);
  renderStep(0);
}

// The step shown now, coming in from the side it was gone to (dir: 1 forward, -1 back, 0 none)
function renderStep(dir) {
  const c = CHAPTERS[ch];
  const u = tx().ui;
  const [title, sum] = tx().chapters[c.id];
  const where = app.querySelector('.where');
  where.innerHTML = `${I(c.icon)}<span>${ch + 1} · ${esc(title)}</span>`;
  [...app.querySelectorAll('.bars i')].forEach((b, k) => b.style.setProperty('--p', k < ch ? 1 : k > ch ? 0 : st / (steps(ch) - 1)));
  app.querySelector('.dots').innerHTML = Array.from({ length: steps(ch) }, (_, k) => `<i class="${k === st ? 'on' : k < st ? 'done' : ''}"></i>`).join('');
  const last = ch === CHAPTERS.length - 1 && st === steps(ch) - 1;
  app.querySelector('.next').innerHTML = last ? `${esc(u.done)}${I('check')}` : `${esc(u.next)}${I('chevron_right')}`;
  if (st === steps(ch) - 1 && !seen.has(c.id)) { seen.add(c.id); localStorage.setItem('seen', JSON.stringify([...seen])); }

  stopScene();
  stopScene = () => {};
  const old = [...deck.children];
  for (const o of old) { o.className = `step ${dir < 0 ? 'leave-l' : 'leave-r'}`; setTimeout(() => o.remove(), 420); }
  const el = document.createElement('div');
  el.className = `step ${dir > 0 ? 'enter-r' : dir < 0 ? 'enter-l' : ''}`;
  if (st === 0) {
    el.innerHTML = `<div class="next-chapter"><div class="disc">${I(c.icon)}</div><div class="num">${esc(u.chapter.replace('{n}', ch + 1))}</div><h2>${esc(title)}</h2><p>${esc(sum)}</p></div>`;
    deck.appendChild(el);
  } else {
    const scene = c.steps[st - 1];
    const [h, p, tip] = tx().steps[scene];
    el.innerHTML = `<div class="ill"><div class="stage"></div></div><div class="words"><h2>${fmt(h)}</h2><p>${fmt(p)}</p>${tip ? `<div class="tip">${I('info')}<span>${fmt(tip)}</span></div>` : ''}</div>`;
    deck.appendChild(el);
    const ill = el.querySelector('.ill');
    fit(ill);
    stopScene = playScene(el.querySelector('.stage'), scene);
  }
  save();
}

function next() {
  if (st < steps(ch) - 1) st++;
  else if (ch < CHAPTERS.length - 1) { ch++; st = 0; }
  else return finish();
  renderStep(1);
}

function prev() {
  if (st > 0) st--;
  else if (ch > 0) { ch--; st = steps(ch) - 1; }
  else return show('contents');
  renderStep(-1);
}

function finish() {
  if (MM) MM.done(); else show('contents');
}

// a swipe sideways over the step goes on or back
function swipes(el) {
  let x0 = null, y0 = 0;
  el.addEventListener('pointerdown', e => { x0 = e.clientX; y0 = e.clientY; });
  el.addEventListener('pointerup', e => {
    if (x0 === null) return;
    const dx = e.clientX - x0, dy = e.clientY - y0;
    x0 = null;
    if (Math.abs(dx) > 50 && Math.abs(dx) > 1.5 * Math.abs(dy)) dx < 0 ? next() : prev();
  });
  el.addEventListener('pointercancel', () => { x0 = null; });
}

addEventListener('resize', () => { const ill = deck?.querySelector('.step:last-child .ill'); if (ill) fit(ill); });

// Android's back: a step back, else to the contents, else to the language page on the first start. False when there is nowhere to go back to.
const tour = {
  back() {
    if (view === 'step') { prev(); return true; }
    if (view === 'lang' && langFrom) { const to = langFrom; langFrom = null; show(to); return true; }
    // on the first start the language page is where it began: back there, and back from there leaves
    if (view === 'contents' && CFG.first) { show('lang'); return true; }
    return false;
  },
};

// where it was, when the app made the page anew; else the language page the first time (or when none was chosen), the contents after
(function start() {
  const [v, c, s] = (CFG.at || '').split(':');
  if (lang) document.documentElement.lang = lang;
  if (v && lang) {
    ch = Math.min(+c || 0, CHAPTERS.length - 1);
    st = Math.min(+s || 0, steps(ch) - 1);
    return show(v);
  }
  show(lang && !CFG.first ? 'contents' : 'lang');
})();
