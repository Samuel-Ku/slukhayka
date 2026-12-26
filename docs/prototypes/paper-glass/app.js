const books = {
  trochy: { title: 'Трохи ненависті', author: 'Джо Аберкромбі', duration: '21 год 14 хв', narrator: 'РІА САН4ЕЗ', genre: 'Фентезі' },
  problema: { title: 'Проблема з миром', author: 'Джо Аберкромбі', duration: '17 год 59 хв', genre: 'Фентезі' },
  vidma: { title: 'Відьма на вимогу', author: 'Неба Крайчик', duration: '4 год 12 хв', genre: 'Фентезі' },
  ispyt: { title: 'Іспит', author: 'Сергій Оріанець', duration: '3 год 20 хв', genre: 'Пригоди' },
  shchur: { title: 'Щур', author: 'Сергій Оріанець', duration: '9 год 40 хв', genre: 'Детектив' },
  vkrady: { title: 'Вкради мене… Зараз!', author: 'Сергій Оріанець', duration: '55 хв', genre: 'Пригоди' }
};

const roots = { listen: 'Слухати', explore: 'Огляд', library: 'Мої книги', friends: 'Друзі' };
const routes = [...Object.keys(roots), 'book', 'player', 'settings', 'achievements'];
const params = new URLSearchParams(location.search);
const panelVariants = ['original', 'clear', 'regular', 'tinted'];
const requestedPanel = params.get('panel');
const playerPanel = panelVariants.includes(requestedPanel) ? requestedPanel : 'clear';
const buttonVariants = ['original', 'bare', 'keys', 'pairs'];
const requestedButtons = params.get('buttons');
const playerButtons = buttonVariants.includes(requestedButtons) ? requestedButtons : 'pairs';
const previewMode = params.get('preview');
const panelPreview = previewMode === 'panel';
const timerPreview = previewMode === 'timer';
const initial = panelPreview || timerPreview ? 'player' : params.get('screen');
const timerPresets = [15, 30, 45, 60];
const maxTimerMinutes = 360;
const liquid = document.body.hasAttribute('data-liquid');
const firstRoute = routes.includes(initial) ? initial : (liquid ? 'player' : 'listen');
const app = document.querySelector('#app');
const dialog = document.querySelector('#sheet');
const notice = document.querySelector('#announcement');
const state = {
  route: firstRoute, root: roots[firstRoute] ? firstRoute : 'listen',
  from: 'listen', bookFrom: 'listen', settingsFrom: 'listen',
  selected: 'trochy', current: 'trochy', playing: false, position: 728, chapter: 30,
  speed: '1×', timer: 0, timerDraft: timerPreview ? 30 : 0, bookmark: false, scenario: 'normal',
  theme: 'paper', glass: true, density: 'comfortable', query: '', catalog: 'all',
  catalogView: 'collections', library: 'books', shelf: 'all', friendView: 'feed',
  saved: new Set(['vidma', 'ispyt']), downloaded: new Set(),
  positions: new Map([['trochy', { chapter: 30, position: 728 }]])
};

function html(value) {
  return String(value).replace(/[&<>"']/g, character => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  })[character]);
}

function cover(id, alt = '') {
  return `<img class="cover" src="../2026-ui-refresh/assets/covers/${books[id].cover ?? id}.webp" alt="${html(alt)}" width="160" height="240">`;
}

function button(label, name, action, kind = '', value = '') {
  return `<button class="icon-button ${kind}" data-action="${action}" data-value="${value}" aria-label="${label}">${icon(name)}</button>`;
}

function chip(label, action, value, selected) {
  return `<button class="chip" data-action="${action}" data-value="${value}" aria-pressed="${selected}">${label}</button>`;
}

function action(label, name, command, style = '', value = '') {
  return `<button class="cta ${style}" data-action="${command}" data-value="${value}">${icon(name, 19)}${label}</button>`;
}

function playbackButton(label, command, size = 25) {
  const name = command === 'start-book' || !state.playing ? 'play' : 'pause';
  return `<button class="play-button" data-action="${command}" aria-label="${label}">${icon(name, size)}</button>`;
}

function time(seconds) {
  return `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`;
}

function duration() {
  return state.current === 'trochy' ? 2579 : 1800;
}

function chapterPercent() {
  return Math.round(state.position / duration() * 100);
}

function bookPercent() {
  return Math.min(100, Math.round((state.chapter - 1 + state.position / duration()) / chapterCount() * 100));
}

function chapterCount() {
  return state.current === 'trochy' ? 68 : 30;
}

function progress(value, label) {
  return `<span class="progress" role="progressbar" aria-label="${label}" aria-valuenow="${value}" style="--value:${value}%"></span>`;
}

function playLabel() {
  return state.playing ? 'Пауза' : 'Відтворити';
}

function rootHeading(route) {
  return `<div class="brand">${icon('sound', 19)} Слухайка</div>
    <div class="heading"><h1 tabindex="-1">${roots[route]}</h1>
    <div class="heading-tools">${button('Налаштування', 'settings', 'settings', 'outline')}</div></div>`;
}

function pushedHeading(title, back) {
  return `<div class="heading pushed"><h1 tabindex="-1">${title}</h1>
    ${button('Назад', 'back', back, 'outline')}</div>`;
}

function sectionHeader(title, extra = '') {
  return `<div class="section-head"><h2>${title}</h2>${extra}</div>`;
}

function shelf(ids) {
  return `<div class="shelf">${ids.map(id => `<button class="shelf-card" data-action="book" data-value="${id}">
    ${cover(id)}<strong>${books[id].title}</strong><span class="meta">${books[id].author}</span>
  </button>`).join('')}</div>`;
}

function row(id, trailing = '') {
  const book = books[id];
  const description = id === state.current && state.position > 0
    ? `Розділ ${state.chapter} · ${time(state.position)}` : book.duration;
  return `<div class="row"><button class="row-main" data-action="book" data-value="${id}">
    ${cover(id)}<span class="row-copy"><strong>${book.title}</strong><span class="meta">${book.author} · ${description}</span>
    ${id === state.current && state.position > 0 ? progress(bookPercent(), 'Прогрес книжки') : ''}</span>
  </button>${trailing}</div>`;
}

function rowButton(label, command, value = '', detail = '') {
  return `<button class="row-button" data-action="${command}" data-value="${value}"><span class="row-copy">
    <strong>${label}</strong>${detail ? `<span class="meta">${detail}</span>` : ''}</span>${icon('right', 18)}</button>`;
}

function listen() {
  if (state.scenario === 'empty') {
    return rootHeading('listen') + empty('Тут буде те, що слухаєш', 'Знайди книжку в Огляді, щоб почати.', action('Відкрити Огляд', 'arrow', 'nav', '', 'explore'));
  }
  const book = books[state.current];
  const status = state.playing ? 'Зараз звучить' : 'Продовжити';
  return `${rootHeading('listen')}
    <section class="hero" aria-label="${status}">
      ${cover(state.current)}
      <div class="hero-details">
        <p class="meta"><strong>${status}</strong></p>
        <button class="plain-button hero-open" data-action="book" data-value="${state.current}"><h2 class="book-title hero-title">${book.title}</h2></button>
        <p class="meta">${book.author}</p>
        ${book.narrator ? `<p class="meta">Читає ${book.narrator}</p>` : ''}
      </div>
      <div class="hero-bottom">
        <div>${progress(chapterPercent(), 'Прогрес розділу')}<span class="meta">Розділ ${state.chapter} · ${time(state.position)} із ${time(duration())}</span></div>
        ${playbackButton(state.playing ? 'Відкрити плеєр' : 'Продовжити слухати', 'resume')}
      </div>
    </section>
    <section>${sectionHeader('Продовжити серію')}${row('problema')}</section>
    <section>${sectionHeader('Нещодавно додані')}${shelf(['vidma', 'ispyt', 'shchur'])}</section>`;
}

function search() {
  return `<label class="sr-only" for="query">Пошук за назвою чи автором</label>
    <div class="search">${icon('search', 20)}<input id="query" type="search" value="${html(state.query)}" placeholder="Книжка або автор">
    <button class="icon-button" data-action="clear-query" aria-label="Очистити пошук" ${state.query ? '' : 'hidden'}>${icon('close')}</button></div>`;
}

function empty(title, explanation, next = '') {
  return `<section class="empty"><h2 class="book-title">${title}</h2><p class="meta">${explanation}</p>${next ? `<div class="actions">${next}</div>` : ''}</section>`;
}

function matches(id) {
  const book = books[id];
  const query = state.query.trim().toLocaleLowerCase('uk');
  return `${book.title} ${book.author}`.toLocaleLowerCase('uk').includes(query);
}

function matchedRows(visible) {
  return visible.length ? visible.map(id => row(id)).join('') :
    empty('Нічого не знайшлося', 'Спробуй іншу назву, автора або фільтр.');
}

function exploreResults() {
  const ids = Object.keys(books).filter(id => matches(id) && (state.catalog === 'all' || books[id].genre === state.catalog));
  if (state.query.trim() || state.catalog !== 'all' || state.catalogView === 'all') {
    return `${sectionHeader(state.query.trim() ? 'Результати пошуку' : 'Усі книжки')}${matchedRows(ids)}`;
  }
  if (state.scenario === 'offline') {
    return empty('Огляд зараз недоступний', 'Завантажені книжки є в «Моїх книгах».', action('До моїх книг', 'arrow', 'nav', '', 'library'));
  }
  return `<div class="editorial">
    <div class="editorial-art">${cover('problema')}${cover('trochy')}</div>
    <div><h2 class="book-title">Світ Джо Аберкромбі</h2><button class="text-button" data-action="catalog-filter" data-value="Фентезі">Дивитися добірку ${icon('arrow', 15)}</button></div>
    </div><section>${sectionHeader('На вечір')}${shelf(['vidma', 'shchur', 'ispyt'])}</section>
    <section>${sectionHeader('Новинки')}${row('vkrady')}${row('problema')}</section>`;
}

function explore() {
  return `${rootHeading('explore')}${search()}
    <div class="segmented" aria-label="Розділи Огляду">
    ${chip('Добірки', 'catalog-view', 'collections', state.catalogView === 'collections')}
    ${chip('Усі книжки', 'catalog-view', 'all', state.catalogView === 'all')}
    ${button('Фільтри', 'filter', 'catalog-sheet', 'outline')}
    </div><div id="results">${exploreResults()}</div>`;
}

function libraryResults() {
  if (state.scenario === 'empty') {
    return empty('Мої книги порожні', 'Тут зʼявляться книжки, які ти слухаєш або зберігаєш.', action('Знайти книжку', 'search', 'nav', '', 'explore'));
  }
  if (state.library === 'shelves' && !state.query.trim()) {
    return sectionHeader('Полиці') + rowButton('Завантажені', 'library-shelf', 'downloaded') +
      rowButton('Слухаю', 'library-shelf', 'listening');
  }
  const personal = new Set([...state.positions.keys(), ...state.saved, ...state.downloaded]);
  const ids = [...(state.library === 'saved' ? state.saved : personal)].filter(id => matches(id) &&
    (state.shelf === 'all' || (state.shelf === 'downloaded' ? state.downloaded.has(id) : id === state.current)));
  const name = state.library === 'saved' ? 'Збережені' : state.shelf === 'downloaded' ? 'Завантажені' : state.shelf === 'listening' ? 'Слухаю' : 'Книжки';
  if (!ids.length && !state.query.trim()) return empty(name, 'На цій полиці поки немає книжок.');
  return sectionHeader(name) + matchedRows(ids);
}

function library() {
  return `${rootHeading('library')}${search()}
    <div class="segmented" aria-label="Розділи «Мої книги»">
    ${chip('Книжки', 'library-view', 'books', state.library === 'books')}
    ${chip('Полиці', 'library-view', 'shelves', state.library === 'shelves')}
    ${chip('Збережені', 'library-view', 'saved', state.library === 'saved')}
    </div><div id="results">${libraryResults()}</div>`;
}

function friends() {
  let content = empty('Поки тихо', 'Тут будуть новини від людей, яких ти додаси.');
  if (state.friendView === 'contacts') content = empty('Друзі', 'У цьому прикладі список друзів порожній.');
  if (state.friendView === 'requests') content = empty('Запитів немає', 'Нові запити зʼявляться тут.');
  if (state.friendView === 'feed' && state.scenario !== 'empty') {
    content = `<section>${sectionHeader('Сьогодні')}
      <div class="row"><span class="avatar" aria-hidden="true">М</span>
      <div class="row-copy"><strong>Марія почала слухати</strong><span class="meta">Сьогодні о 09:14</span></div></div>
      ${row('vidma')}</section>`;
  }
  return `${rootHeading('friends')}<div class="segmented" aria-label="Розділи Друзів">
    ${chip('Стрічка', 'friend-view', 'feed', state.friendView === 'feed')}
    ${chip('Друзі', 'friend-view', 'contacts', state.friendView === 'contacts')}
    ${chip('Запити', 'friend-view', 'requests', state.friendView === 'requests')}
    </div>${content}`;
}

function bookPage() {
  const id = state.selected;
  const book = books[id];
  const cached = state.downloaded.has(id);
  return `<div class="brand">${icon('sound', 19)} Слухайка</div>
    <div class="heading">${button('Назад', 'back', 'back-book', 'outline')}</div>
    <div class="detail-hero">${cover(id)}<div>
      <h1 class="book-title" tabindex="-1">${book.title}</h1><p class="meta">${book.author}</p>
      ${book.narrator ? `<p class="meta">Читає ${book.narrator}</p>` : ''}
      <p class="meta">Українська · ${book.genre}</p><p class="meta">${book.duration}</p>
    </div></div>
    <div class="actions">${action(state.positions.has(id) ? 'Продовжити' : 'Слухати', 'play', 'start-book', 'primary')}
      ${action(cached ? 'Завантажено' : 'Завантажити', cached ? 'check' : 'download', 'download')}
      <button class="icon-button outline" data-action="save" aria-pressed="${state.saved.has(id)}" aria-label="Зберегти книжку">${icon(state.saved.has(id) ? 'check' : 'bookmark')}</button>
    </div>
    ${state.scenario === 'offline' && !cached ? `<div class="notice"><strong>Без мережі</strong><p class="meta">Для цієї начитки потрібне зʼєднання.</p></div>` : ''}
    <section>${sectionHeader('Про книжку')}<p class="copy">${id === 'trochy' ? 'Перша книжка трилогії «Епоха божевілля». У світі, який давно знає ціну війни, починається доба машин.' : `${book.title} · ${book.genre.toLocaleLowerCase('uk')} від ${book.author}.`}</p></section>
    <section>${sectionHeader('Начитка')}${rowButton(book.narrator ?? 'Українською', 'editions', '', 'Джерела та доступність')}</section>`;
}

function settings() {
  return `${pushedHeading('Налаштування', 'back-settings')}
    <section>${sectionHeader('Вигляд')}
      <div class="segmented" aria-label="Тема">
      ${chip('Авто', 'theme', 'auto', state.theme === 'auto')}
      ${chip('Папір', 'theme', 'paper', state.theme === 'paper')}
      ${chip('Чорнило', 'theme', 'ink', state.theme === 'ink')}
      </div>
      <div class="segmented" aria-label="Щільність">
      ${chip('Зручно', 'density', 'comfortable', state.density === 'comfortable')}
      ${chip('Компактно', 'density', 'compact', state.density === 'compact')}
      </div>
      <div class="segmented" aria-label="Прозорість керування">
      ${chip('Скло', 'glass', 'glass', state.glass)}
      ${chip('Суцільні панелі', 'glass', 'opaque', !state.glass)}
      </div>
    </section>
    <section>${sectionHeader('Слухання')}${rowButton('Досягнення', 'achievements')}</section>
    <section>${sectionHeader('Стани прототипу')}
      <div class="segmented" aria-label="Сценарії">
      ${chip('Звичайний', 'scenario', 'normal', state.scenario === 'normal')}
      ${chip('Немає даних', 'scenario', 'empty', state.scenario === 'empty')}
      ${chip('Завантаження', 'scenario', 'loading', state.scenario === 'loading')}
      ${chip('Офлайн', 'scenario', 'offline', state.scenario === 'offline')}
      ${chip('Помилка', 'scenario', 'error', state.scenario === 'error')}
      </div>
    </section>`;
}

function achievements() {
  return `${pushedHeading('Досягнення', 'back-achievements')}
    <section class="notice"><h2 class="book-title">Мій рік</h2><p class="achievement-number book-title">12 <span>годин</span></p><p class="meta">2 книжки завершено</p></section>
    <section>${sectionHeader('Відзнаки')}
    <div class="row achievement"><span class="avatar">${icon('star')}</span><div class="row-copy"><strong>Перша книжка</strong><span class="meta">Здобуто</span></div></div>
    <div class="row achievement"><span class="avatar">${icon('star')}</span><div class="row-copy"><strong>Сім днів поспіль</strong><span class="meta">3 із 7 днів</span>${progress(43, 'До відзнаки')}</div></div></section>`;
}

function playerNotice() {
  if (state.scenario === 'loading') return `<div class="notice" role="status"><strong>Завантажуємо розділ…</strong></div>`;
  if (state.scenario === 'error') return `<div class="notice error" role="status"><strong>Не вдалося відкрити аудіо</strong><p class="meta">Місце прослуховування збережено.</p>${action('Спробувати ще', 'arrow', 'retry')}</div>`;
  if (state.scenario === 'offline' && !state.downloaded.has(state.current)) return `<div class="notice" role="status"><strong>Немає зʼєднання</strong><p class="meta">Цю начитку ще не завантажено.</p>${action('Спробувати ще', 'arrow', 'retry')}</div>`;
  return '';
}

function playerControls(blocked) {
  return `<div class="player-controls" data-panel="${playerPanel}" data-buttons="${playerButtons}">
      <div class="timeline-label meta"><span>Книжка</span><span id="book-percent">${bookPercent()}%</span></div>
      ${progress(bookPercent(), 'Прогрес книжки')}
      <label class="sr-only" for="seek">Позиція в розділі</label>
      <input id="seek" class="seek" type="range" min="0" max="${duration()}" step="1" value="${state.position}" style="--seek:${chapterPercent()}%" aria-valuetext="${time(state.position)} із ${time(duration())}" ${blocked ? 'disabled' : ''}>
      <div class="times"><span><strong id="elapsed">${time(state.position)}</strong> / ${time(duration())}</span><span>Розділ</span></div>
      <div class="transport" aria-label="Керування відтворенням">
        ${button('Попередній розділ', 'previous', 'previous', 'glass')}
        ${button('На 15 секунд назад', 'rewind', 'rewind', 'glass')}
        <button class="play-button" data-action="toggle-play" aria-label="${playLabel()}" ${blocked ? 'disabled' : ''}>${icon(state.playing ? 'pause' : 'play', 32)}</button>
        ${button('На 30 секунд уперед', 'forward', 'forward', 'glass')}
        ${button('Наступний розділ', 'next', 'next', 'glass')}
      </div>
      <div class="tools">
        <button class="tool" data-action="speed" aria-label="Швидкість, ${state.speed}">${icon('explore', 20)}<span>${state.speed}</span></button>
        <button class="tool" data-action="timer" aria-label="Таймер${state.timer ? ', ' + timerLabel(state.timer) : ''}" aria-pressed="${state.timer > 0}">${icon('timer', 20)}<span>${state.timer ? timerLabel(state.timer) : 'Таймер'}</span></button>
        <button class="tool" data-action="bookmark" aria-pressed="${state.bookmark}">${icon(state.bookmark ? 'check' : 'bookmark', 20)}<span>Закладка</span></button>
        <button class="tool" data-action="chapters">${icon('chapters', 20)}<span>Розділи</span></button>
      </div>
    </div>`;
}

function player() {
  if (timerPreview) {
    return `<section class="player player-preview timer-preview" aria-label="Таймер сну"><div class="timer-card"><h2>Таймер сну</h2>${timerPicker()}</div></section>`;
  }
  if (panelPreview) {
    return `<section class="player player-preview" aria-label="Керування плеєром">${playerControls(playbackBlocked())}</section>`;
  }
  const book = books[state.current];
  const blocked = playbackBlocked();
  const status = state.playing ? 'Зараз звучить' : 'На паузі';
  const source = state.downloaded.has(state.current) ? 'На пристрої' : 'Онлайн';
  const shelf = liquid ? `<nav class="player-shelf" aria-label="Книжки">
    <strong>Книжки</strong><div>${Object.keys(books).map(id =>
      `<button data-action="book" data-value="${id}" aria-label="${html(books[id].title)}" aria-current="${id === state.current}">${cover(id)}</button>`
    ).join('')}</div></nav>` : '';
  return `<section class="player" aria-label="Плеєр">
    ${liquid ? `<div class="ambient" aria-hidden="true">${cover(state.current)}</div>` : ''}
    <header class="player-head">
      ${button('Згорнути плеєр', 'down', 'close-player')}
      <div><strong>${blocked ? 'Плеєр' : status}</strong>${blocked ? '' : `<p class="meta">${source}</p>`}</div>
      ${button('Ще', 'more', 'player-menu')}
    </header>
    <div class="player-body">
      <figure class="artwork">${cover(state.current, `Обкладинка «${book.title}»`)}</figure>
      <div class="player-title"><h1 class="book-title" tabindex="-1">${book.title}</h1>
        <p class="meta">${book.author}${book.narrator ? ' · ' + book.narrator : ''}</p>
        <p class="meta chapter-name">Розділ ${state.chapter}</p>
      </div>
    </div>
    ${playerNotice()}
    ${playerControls(blocked)}
    ${shelf}
  </section>`;
}

function nav(route) {
  return `<nav class="nav" aria-label="Головна навігація">${Object.entries(roots).map(([id, label]) =>
    `<button class="nav-item" data-action="nav" data-value="${id}" ${id === route ? 'aria-current="page"' : ''}>
      <span>${icon(id, 21)}</span><span>${label}</span>
    </button>`).join('')}</nav>`;
}

function mini() {
  return `<div class="mini glass">
    <button class="mini-info" data-action="open-player" aria-label="Відкрити плеєр, ${books[state.current].title}">
      ${cover(state.current)}<span class="row-copy"><strong>${books[state.current].title}</strong>
      <span class="meta">Розділ ${state.chapter} · ${time(state.position)}</span>${progress(bookPercent(), 'Прогрес книжки')}</span>
    </button>${playbackButton(playLabel(), 'toggle-mini', 22)}</div>`;
}

const views = { listen, explore, library, friends, book: bookPage, settings, achievements };
const wide = matchMedia('(min-width: 840px)');
const systemDark = matchMedia('(prefers-color-scheme: dark)');

function inkTheme() {
  return state.theme === 'ink' || (state.theme === 'auto' && systemDark.matches);
}

function render({ focus = false, preserve = false } = {}) {
  const active = document.activeElement;
  const activeAction = preserve && active?.dataset.action;
  const activeValue = active?.dataset.value;
  const route = state.route;
  const pane = route === 'player' && wide.matches && !liquid && !panelPreview && !timerPreview;
  const base = pane ? state.from : route;
  const classes = `${inkTheme() ? 'ink' : 'paper'} ${state.glass ? '' : 'opaque'} ${state.density === 'compact' ? 'compact' : ''}`;
  const root = Boolean(roots[base]);
  const miniVisible = root && base !== 'listen' && state.scenario !== 'empty' && !pane;
  const baseView = route === 'player' && !pane ? '' : `<div class="app-shell ${classes}">
    <div class="surface"><main class="page">${views[base]()}</main>
    ${root ? `<footer class="chrome">${miniVisible ? mini() : ''}${nav(base)}</footer>` : ''}</div></div>`;
  const playerView = route === 'player' ? `<div class="app-shell ${classes}">${player()}</div>` : '';
  app.innerHTML = `<div class="stage ${pane ? 'with-pane' : ''}">${baseView}${playerView}</div>`;
  for (const control of app.querySelectorAll('.transport .glass')) control.disabled = playbackBlocked();
  if (focus) {
    (app.querySelector('.player h1') ?? app.querySelector('h1'))?.focus({ preventScroll: true });
    window.scrollTo(0, 0);
  } else if (activeAction) {
    [...app.querySelectorAll('[data-action]')].find(item => item.dataset.action === activeAction &&
      item.dataset.value === activeValue)?.focus({ preventScroll: true });
  }
}

function navigate(route, push = true) {
  const previous = state.route;
  state.route = route;
  if (roots[route]) state.root = route;
  const url = new URL(location.href);
  if (push) {
    if (url.searchParams.get('screen') !== route) {
      url.searchParams.set('screen', route);
      history.pushState({ route, from: previous }, '', url);
    }
  } else if (url.searchParams.get('screen') !== route) {
    url.searchParams.set('screen', route);
    history.replaceState({ route }, '', url);
  }
  render({ focus: true });
}

function backTo(route) {
  if (history.state?.from === route) history.back();
  else navigate(route, false);
}

function updateQuery(value) {
  state.query = value;
  document.querySelector('[data-action=clear-query]').hidden = !value;
  const results = document.querySelector('#results');
  results.innerHTML = (state.route === 'player' ? state.from : state.route) === 'explore' ? exploreResults() : libraryResults();
  notice.textContent = `Результатів: ${results.querySelectorAll('.row-main').length}`;
}

function openSheet(title, content) {
  dialog.classList.toggle('ink', state.route === 'player' || inkTheme());
  dialog.innerHTML = `<div class="sheet-head"><h2 id="sheet-title">${title}</h2>
    ${button('Закрити', 'close', 'close-sheet')}</div>${content}`;
  dialog.showModal();
}

function option(label, command, value, selected) {
  return `<button class="row-button sheet-option" data-action="${command}" data-value="${value}" aria-pressed="${selected}">
    <strong>${label}</strong>${selected ? icon('check', 18) : ''}</button>`;
}

function timerLabel(minutes) {
  if (!minutes) return 'Вимкнено';
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  return [hours && `${hours} год`, rest && `${rest} хв`].filter(Boolean).join(' ');
}

function timerPercent(minutes) {
  return `${minutes / maxTimerMinutes * 100}%`;
}

function timerPicker() {
  const durationLabel = timerLabel(state.timerDraft);
  return `<div class="timer-picker">
    <div class="timer-material">
      <label class="timer-caption" for="timer-range">Тривалість</label>
      <output class="timer-value" for="timer-range" aria-live="off">${durationLabel}</output>
      <input id="timer-range" class="timer-range" type="range" min="0" max="${maxTimerMinutes}" step="5"
        value="${state.timerDraft}" aria-valuetext="${durationLabel}" style="--timer-position:${timerPercent(state.timerDraft)}">
      <div class="timer-limits" aria-hidden="true"><span>0</span><span>${timerLabel(maxTimerMinutes)}</span></div>
    </div>
    <div class="timer-presets" aria-label="Тривалість таймера">
      ${[timerPresets.slice(0, 2), timerPresets.slice(2)].map(pair => `<div class="timer-pair">
        ${pair.map(value => chip(`${value} хв`, 'timer-draft', value, value === state.timerDraft)).join('')}
      </div>`).join('')}
    </div>
    <div class="timer-footer">
      ${chip('Вимкнено', 'timer-draft', 0, state.timerDraft === 0)}
      <button class="cta timer-confirm" data-action="confirm-timer">Готово</button>
    </div>
  </div>`;
}

function chooseTimerMinutes(minutes) {
  state.timerDraft = minutes;
  const picker = document.querySelector('.timer-picker');
  const label = timerLabel(minutes);
  const slider = picker.querySelector('#timer-range');
  slider.value = minutes;
  slider.setAttribute('aria-valuetext', label);
  slider.style.setProperty('--timer-position', timerPercent(minutes));
  picker.querySelector('.timer-value').textContent = label;
  for (const preset of picker.querySelectorAll('[data-action=timer-draft]')) {
    preset.setAttribute('aria-pressed', Number(preset.dataset.value) === minutes);
  }
}

function announce(message) {
  notice.textContent = message;
}

function playbackBlocked() {
  return ['loading', 'error'].includes(state.scenario) ||
    (state.scenario === 'offline' && !state.downloaded.has(state.current));
}

function openPlayer(start = false) {
  if (state.route === 'book' && state.bookFrom === 'player') {
    if (start && !playbackBlocked()) state.playing = true;
    backTo('player');
    return;
  }
  if (state.route !== 'player') state.from = state.route;
  if (start && !playbackBlocked()) {
    state.playing = true;
    setPosition(state.position);
  }
  navigate('player');
}

function shiftChapter(next) {
  if (next < 1 || next > chapterCount()) return;
  state.chapter = next;
  setPosition(0);
}

function setPosition(next) {
  state.position = Math.max(0, Math.min(duration(), next));
  state.positions.set(state.current, { chapter: state.chapter, position: state.position });
}

function startBook() {
  if (state.current !== state.selected) {
    state.current = state.selected;
    const saved = state.positions.get(state.current);
    state.chapter = saved?.chapter ?? 1;
    state.position = saved?.position ?? 0;
    state.bookmark = false;
  }
  openPlayer(true);
}

const commands = {
  nav(value) { state.query = ''; navigate(value); },
  book(value) { state.selected = value; state.bookFrom = state.route; navigate('book'); },
  'back-book'() { backTo(state.bookFrom); },
  settings() { state.settingsFrom = state.route; navigate('settings'); },
  'back-settings'() { backTo(state.settingsFrom); },
  achievements() { navigate('achievements'); },
  'back-achievements'() { backTo('settings'); },
  'open-player'() { openPlayer(); },
  'close-player'() { backTo(state.from); },
  resume() { openPlayer(true); },
  'start-book': startBook,
  'toggle-play'() { if (!playbackBlocked()) state.playing = !state.playing; },
  'toggle-mini'() { if (!playbackBlocked()) state.playing = !state.playing; else openPlayer(); },
  previous() { shiftChapter(state.chapter - 1); },
  next() { shiftChapter(state.chapter + 1); },
  rewind() { setPosition(state.position - 15); },
  forward() { setPosition(state.position + 30); },
  bookmark() { state.bookmark = !state.bookmark; announce(state.bookmark ? 'Закладку додано' : 'Закладку прибрано'); },
  speed() { openSheet('Швидкість', ['0,75×', '1×', '1,25×', '1,5×', '2×'].map(value => option(value, 'set-speed', value, value === state.speed)).join('')); },
  'set-speed'(value) { state.speed = value; dialog.close(); announce('Швидкість ' + value); },
  timer() {
    state.timerDraft = state.timer;
    openSheet('Таймер сну', timerPicker());
  },
  'timer-draft'(value) { chooseTimerMinutes(Number(value)); },
  'confirm-timer'() {
    state.timer = state.timerDraft;
    if (dialog.open) dialog.close();
    announce(state.timer ? `Таймер на ${timerLabel(state.timer)}` : 'Таймер вимкнено');
  },
  chapters() {
    const start = Math.max(1, state.chapter - 2);
    const chapters = Array.from({ length: Math.min(5, chapterCount() - start + 1) }, (_, index) => start + index);
    openSheet('Розділи', chapters.map(value => option(`Розділ ${value}`, 'set-chapter', value, value === state.chapter)).join(''));
  },
  'set-chapter'(value) { shiftChapter(Number(value)); dialog.close(); announce(`Розділ ${value}`); },
  'player-menu'() { openSheet('Книжка', rowButton('Сторінка книжки', 'player-book')); },
  'player-book'() { dialog.close(); state.bookFrom = 'player'; state.selected = state.current; navigate('book'); },
  'close-sheet'() { dialog.close(); },
  retry() { state.scenario = 'normal'; state.playing = true; setPosition(state.position); announce('Відтворення відновлено'); },
  save() {
    const id = state.selected;
    if (state.saved.has(id)) { state.saved.delete(id); announce('Книжку прибрано зі збережених'); }
    else { state.saved.add(id); announce('Книжку збережено'); }
  },
  download() {
    if (state.downloaded.has(state.selected)) { announce('Книжку вже завантажено'); return; }
    if (state.scenario === 'offline') { announce('Для завантаження потрібне зʼєднання'); return; }
    state.downloaded.add(state.selected);
    announce('Книжку завантажено в прототипі');
  },
  editions() {
    const book = books[state.selected];
    openSheet('Начитка та джерела', `<div class="notice"><strong>${book.narrator ?? 'Українська начитка'}</strong>
      <p class="meta">${state.downloaded.has(state.selected) ? 'Завантажено на пристрій' : 'Доступно онлайн'}</p></div>`);
  },
  'catalog-view'(value) { state.catalogView = value; state.catalog = 'all'; },
  'catalog-sheet'() { openSheet('Жанр', ['all', 'Фентезі', 'Пригоди', 'Детектив'].map(value => option(value === 'all' ? 'Усі жанри' : value, 'catalog-filter', value, value === state.catalog)).join('')); },
  'catalog-filter'(value) { state.catalog = value; dialog.close(); },
  'library-view'(value) { state.library = value; state.shelf = 'all'; },
  'library-shelf'(value) { state.library = 'books'; state.shelf = value; },
  'friend-view'(value) { state.friendView = value; },
  theme(value) { state.theme = value; },
  density(value) { state.density = value; },
  glass(value) { state.glass = value === 'glass'; },
  scenario(value) { state.scenario = value; if (playbackBlocked()) state.playing = false; }
};

const directActions = new Set(['nav', 'book', 'back-book', 'settings', 'back-settings', 'achievements',
  'back-achievements', 'open-player', 'close-player', 'resume', 'start-book', 'player-book']);
const sheetActions = new Set(['speed', 'timer', 'chapters', 'player-menu', 'close-sheet', 'editions', 'catalog-sheet', 'timer-draft']);

document.addEventListener('click', event => {
  const target = event.target.closest('button[data-action]');
  if (!target || target.disabled) return;
  const { action: command, value } = target.dataset;
  if (command === 'clear-query') {
    const input = document.querySelector('#query');
    input.value = '';
    input.focus();
    updateQuery('');
    return;
  }
  commands[command]?.(value);
  if (!directActions.has(command) && !sheetActions.has(command) && !dialog.open) {
    render({ preserve: true });
    const opener = { 'set-speed': 'speed', 'confirm-timer': 'timer', 'set-chapter': 'chapters', 'catalog-filter': 'catalog-sheet' }[command];
    if (opener) app.querySelector(`[data-action="${opener}"]`)?.focus({ preventScroll: true });
  }
});

document.addEventListener('input', event => {
  if (event.target.id === 'timer-range') chooseTimerMinutes(Number(event.target.value));
  if (event.target.id === 'query') updateQuery(event.target.value);
  if (event.target.id === 'seek') {
    setPosition(Number(event.target.value));
    event.target.style.setProperty('--seek', chapterPercent() + '%');
    event.target.setAttribute('aria-valuetext', `${time(state.position)} із ${time(duration())}`);
    document.querySelector('#elapsed').textContent = time(state.position);
    document.querySelector('#book-percent').textContent = bookPercent() + '%';
    const total = document.querySelector('.player-controls .progress');
    total.setAttribute('aria-valuenow', bookPercent());
    total.style.setProperty('--value', bookPercent() + '%');
  }
});

window.addEventListener('popstate', () => {
  if (dialog.open) dialog.close();
  const route = new URLSearchParams(location.search).get('screen');
  navigate(routes.includes(route) ? route : firstRoute, false);
});
wide.addEventListener('change', () => render());
systemDark.addEventListener('change', () => render());
render();
