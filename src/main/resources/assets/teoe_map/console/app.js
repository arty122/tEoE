// Console web di tEoE Map (WP-134), nessuna libreria. Un solo comando: un goal per un giocatore (WP-139). I dati vengono solo dall'istanza che serve la pagina.
// Nomi ed etichette arrivano da altre istanze: si scrivono solo con textContent o fillText, mai come HTML.
'use strict';

(() => {
	const TILE = 256; // celle per lato di un tile
	const MAX_LEVEL = 8;
	const MAX_REQUESTS = 6;
	const MAX_TILES = 512;
	const POLL = 1000;
	const RETRY = [1000, 2000, 5000, 10000];
	const SNAP = 256; // blocchi oltre cui una freccia salta invece di scivolare
	const MIN_SCALE = 1 / 8192;
	const MAX_SCALE = 4;
	const LABEL = 'teoe-console v1 login'; // la stessa di ConsoleAuth
	const OVERWORLD = 'minecraft:overworld';
	const NETHER = 'minecraft:the_nether';
	const END = 'minecraft:the_end';
	const DIMS = [OVERWORLD, NETHER, END];
	const NETHER_SCALE = 8; // blocchi dell'Overworld per blocco del Nether
	const MIN_CELL = 3; // pixel veri: sotto, le tracce dell'overlay sono opache (tile_inset.fsh)
	const LONG_PRESS = 500; // ms di tocco fermo che aprono il modulo del goal
	const PRESS_SLOP = 8; // pixel oltre cui il dito trascina
	const RESULT_TIME = 15000; // ms per cui un esito resta sullo schermo a modulo chiuso
	const PREPARE_BUDGET = 8; // ms per disegno per preparare le immagini dell'overlay

	/**
	 * Le viste, nell'ordine del gioco (ViewManager.cycle). `space`: la dimensione delle coordinate; `shows`: le
	 * dimensioni mostrate, dall'alto in basso, con i blocchi della vista per ogni loro blocco.
	 */
	const VIEWS = [
		{id: 'overworld', space: OVERWORLD, shows: [{dim: OVERWORLD, scale: 1}]},
		{id: 'the_nether', space: NETHER, shows: [{dim: NETHER, scale: 1}]},
		{id: 'overlay', space: OVERWORLD, shows: [{dim: OVERWORLD, scale: 1}, {dim: NETHER, scale: NETHER_SCALE}]},
		{id: 'the_end', space: END, shows: [{dim: END, scale: 1}]},
	];

	const $ = id => document.getElementById(id);
	const canvas = $('map');
	const ctx = canvas.getContext('2d');

	let strings = {};
	let running = false; // con un accesso
	let pollTimer = 0;
	let pollBusy = false;
	let failures = 0;
	let epoch = 0; // cambia a ogni accesso e uscita: una risposta di prima non conta

	let cursor = -1;
	let ready = false;
	let server = '';
	let players = new Map(); // id → giocatore, con la posizione da cui scivola
	let follow = null;
	let centered = false;
	let overlay = {alpha: 1, inset: 1}; // aspetto della vista overlay, dalla config del gioco
	const view = {kind: VIEWS[0], x: 0, z: 0, scale: 0.25}; // centro in blocchi di kind.space, pixel CSS per blocco

	let tiles = new Map(); // chiave → {bitmap, overlay, loaded, loading, stale, retryAt, drawn}, dal meno usato
	let draws = 0; // il numero del disegno in corso: un tile con questo in `drawn` è sullo schermo
	let generation = 0; // cambia quando si ricarica tutto
	let requests = 0;
	let frame = 0;

	// ---------------------------------------------------------------- testi

	const text = (key, ...args) => {
		let i = 0;
		return (strings['teoe_map.' + key] ?? key).replace(/%s/g, () => String(args[i++]));
	};
	const page = (key, ...args) => text('console.page.' + key, ...args);
	const dimName = dim => text('view.' + dim.slice(dim.indexOf(':') + 1));
	const group = v => String(v).replace(/\B(?=(\d{3})+$)/g, '.');
	const coords = (x, z) => `X ${group(Math.floor(x))}  Z ${group(Math.floor(z))}`;

	// ---------------------------------------------------------------- accesso

	const base64 = bytes => btoa(String.fromCharCode(...bytes))
		.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
	const unbase64 = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));

	async function login(token) {
		if (!window.crypto || !crypto.subtle) {
			return page('error.browser');
		}
		const enc = new TextEncoder();
		const {challenge} = await (await fetch('/api/challenge')).json();
		const nonce = crypto.getRandomValues(new Uint8Array(32));
		const key = await crypto.subtle.importKey('raw', enc.encode(token.trim().slice(0, 128)),
			{name: 'HMAC', hash: 'SHA-256'}, false, ['sign']);
		const message = new Uint8Array([...enc.encode(LABEL), ...unbase64(challenge), ...nonce]);
		const proof = new Uint8Array(await crypto.subtle.sign('HMAC', key, message));
		const r = await fetch('/api/login', {
			method: 'POST',
			headers: {'Content-Type': 'application/json'},
			body: JSON.stringify({challenge, nonce: base64(nonce), proof: base64(proof)}),
		});
		return r.ok ? null : r.status === 429 ? page('error.blocked') : r.status === 401 ? page('error.token')
			: page('error.network');
	}

	$('login-form').addEventListener('submit', async e => {
		e.preventDefault();
		const input = $('token');
		if (!input.value.trim()) {
			return;
		}
		$('enter').disabled = true;
		$('login-error').textContent = '';
		let error;
		try {
			const pending = login(input.value);
			input.value = ''; // il token resta solo nel calcolo
			error = await pending;
		} catch {
			error = page('error.network');
		}
		$('enter').disabled = false;
		if (error === null) {
			enter();
		} else {
			$('login-error').textContent = error;
			input.focus();
		}
	});

	$('exit').addEventListener('click', async () => {
		leave();
		try {
			await fetch('/api/logout', {method: 'POST'});
		} catch {
			// istanza chiusa: la sessione non c'è più
		}
	});

	function enter() {
		epoch++;
		running = true;
		$('login').hidden = true;
		$('app').hidden = false;
		centered = false;
		view.scale = 0.25;
		openView(view.kind, 0, 0);
		resize();
		buildViews();
		poll();
	}

	/** Torna al token e dimentica mappa e giocatori. */
	function leave() {
		epoch++;
		running = false;
		clearTimeout(pollTimer);
		clearTiles();
		players = new Map();
		follow = null;
		cursor = -1;
		ready = false;
		server = '';
		failures = 0;
		closeGoal();
		say('');
		sending = false;
		lastPlayer = null;
		renderPlayers();
		$('coords').textContent = '';
		$('banner').hidden = true;
		ctx.setTransform(1, 0, 0, 1, 0, 0);
		ctx.clearRect(0, 0, canvas.width, canvas.height);
		$('app').hidden = true;
		$('login').hidden = false;
		$('token').focus();
	}

	// ---------------------------------------------------------------- stato

	async function poll() {
		clearTimeout(pollTimer);
		if (!running || pollBusy || document.hidden) {
			return;
		}
		pollBusy = true;
		const mine = epoch;
		let delay = POLL;
		try {
			const r = await fetch('/api/state?since=' + cursor);
			const body = r.ok ? await r.json() : null;
			if (mine === epoch) {
				if (r.status === 401) {
					leave();
				} else if (body) {
					failures = 0;
					apply(body);
				} else {
					throw new Error('stato ' + r.status);
				}
			}
		} catch {
			if (mine === epoch) {
				delay = RETRY[Math.min(failures++, RETRY.length - 1)];
				showBanner();
			}
		}
		pollBusy = false;
		if (running) {
			pollTimer = setTimeout(poll, mine === epoch ? delay : 0);
		}
	}

	document.addEventListener('visibilitychange', () => {
		if (!document.hidden) {
			poll();
			redraw();
		}
	});

	function apply(s) {
		server = s.server;
		ready = s.ready;
		overlay = s.overlay;
		if (ready) {
			// Prima di essere pronta l'istanza non dice i tile cambiati: il numero si tiene solo da qui in poi.
			if (s.reload) {
				clearTiles();
			}
			cursor = s.cursor;
			for (const [dim, level, x, z] of s.tiles) {
				const t = tiles.get(tileKey(dim, level, x, z));
				if (t) {
					t.stale = true;
				}
			}
			updatePlayers(s.players);
			renderGoal();
			if (!centered) {
				centered = true;
				const self = s.players.find(p => p.self && !p.hidden);
				openView(viewOf(self?.dim) ?? VIEWS[0], self ? self.x : 0, self ? self.z : 0);
			}
		}
		showBanner();
		renderPlayers();
		redraw();
	}

	function showBanner() {
		const b = $('banner');
		b.textContent = failures > 0 ? page('lost') : ready ? '' : page('loading');
		b.hidden = b.textContent === '';
	}

	// ---------------------------------------------------------------- giocatori

	function updatePlayers(list) {
		const now = performance.now();
		const next = new Map();
		for (const p of list) {
			const old = players.get(p.id);
			let from = p;
			if (old && !old.hidden && !p.hidden && old.dim === p.dim) {
				const shown = positionOf(old, now);
				if (Math.hypot(p.x - shown.x, p.z - shown.z) <= SNAP) {
					from = shown;
				}
			}
			next.set(p.id, {...p, fromX: from.x, fromZ: from.z, fromYaw: from.yaw, at: now});
		}
		players = next;
		const followed = players.get(follow);
		if (follow !== null && (!followed || followed.hidden)) {
			follow = null; // la mappa si ferma dov'è
		}
	}

	function positionOf(p, now) {
		const t = Math.min(1, (now - p.at) / POLL);
		const turn = ((p.yaw - p.fromYaw) % 360 + 540) % 360 - 180;
		return {
			x: p.fromX + (p.x - p.fromX) * t,
			z: p.fromZ + (p.z - p.fromZ) * t,
			yaw: p.fromYaw + turn * t,
			moving: t < 1 && (p.x !== p.fromX || p.z !== p.fromZ || turn !== 0),
		};
	}

	/** Aggiorna le righe senza rifarle: il fuoco della tastiera resta dov'è. */
	function renderPlayers() {
		$('server').textContent = server;
		const ul = $('players');
		const rows = new Map([...ul.children].map(li => [li.dataset.id, li]));
		let i = 0;
		for (const p of players.values()) {
			let li = rows.get(p.id);
			if (!li) {
				li = playerRow(p.id);
			}
			rows.delete(p.id);
			if (ul.children[i] !== li) {
				ul.insertBefore(li, ul.children[i] ?? null);
			}
			i++;
			fillRow(li, p);
		}
		rows.forEach(li => li.remove());
	}

	function playerRow(id) {
		const li = document.createElement('li');
		li.dataset.id = id;
		const b = document.createElement('button');
		b.type = 'button';
		b.append(span('name'), span('detail'), span('detail doing'), span('detail left'));
		b.addEventListener('click', () => {
			const p = players.get(id);
			if (!p || p.hidden) {
				return;
			}
			follow = follow === id ? null : id;
			renderPlayers();
			redraw();
		});
		li.append(b);
		return li;
	}

	function span(cls) {
		const s = document.createElement('span');
		s.className = cls;
		return s;
	}

	function fillRow(li, p) {
		const b = li.firstElementChild;
		const shown = !p.hidden && DIMS.includes(p.dim);
		b.disabled = !shown;
		b.setAttribute('aria-pressed', String(follow === p.id));
		b.title = shown ? page(follow === p.id ? 'following' : 'follow') : '';
		set(b.querySelector('.name'), p.self ? page('you', p.name) : p.name);
		set(b.querySelector('.detail'), p.hidden ? page('hidden')
			: `${shown ? dimName(p.dim) : p.dim}: ${coords(p.x, p.z)}`);
		const [doing, left] = activityText(p.activity);
		set(b.querySelector('.doing'), doing);
		set(b.querySelector('.left'), left);
	}

	/** Due righe: che cosa fa, e quanto gli manca. L'etichetta è testo di un'altra istanza. */
	function activityText(a) {
		if (!a) {
			return [page('activity.unknown'), ''];
		}
		if (a.state === 'idle') {
			return [page('activity.none'), ''];
		}
		const state = 'nav.state.' + a.state;
		const doing = strings['teoe_map.' + state] ? [text(state)] : []; // uno stato di una versione futura
		if (!a.kind) {
			return [doing.join(''), ''];
		}
		const kind = a.kind === 'trail_follow' ? 'action.nav_follow' : 'nav.kind.' + a.kind;
		doing.push(a.label || (strings['teoe_map.' + kind] ? text(kind) : page('kind.other')));
		const left = [];
		if (a.goalHidden) {
			left.push(page('goal.hidden'));
		}
		if (a.kind !== 'trail_follow' || a.tasks > 1) { // quanti goal ha una trail non si sa
			left.push(a.goals === 1 ? page('goal') : page('goals', group(a.goals)));
		}
		const least = value => a.minimum ? text('nav.distance.min', value) : value;
		if (a.tenths !== undefined) {
			left.push(least(text('nav.distance.km', Math.floor(a.tenths / 10), a.tenths % 10)));
		}
		if (a.eta) {
			left.push(least(text(a.eta[0].slice('teoe_map.'.length), ...a.eta.slice(1))));
		}
		return [doing.join(' · '), left.join(' · ')];
	}

	function set(element, value) {
		if (element.textContent !== value) {
			element.textContent = value;
		}
	}

	// ---------------------------------------------------------------- viste

	function buildViews() {
		$('views').replaceChildren(...VIEWS.map(kind => {
			const b = document.createElement('button');
			b.type = 'button';
			b.dataset.view = kind.id;
			b.textContent = text('view.' + kind.id);
			b.addEventListener('click', () => {
				stopFollowing();
				setView(kind);
			});
			return b;
		}));
		markView();
	}

	function markView() {
		for (const b of $('views').children) {
			b.setAttribute('aria-pressed', String(b.dataset.view === view.kind.id));
		}
	}

	/** La vista di una sola dimensione, undefined se la pagina non la mostra. */
	const viewOf = dim => VIEWS.find(v => v.shows.length === 1 && v.space === dim);

	/** I blocchi della vista attuale per un blocco di `dim`, undefined se la vista non la mostra. */
	const scaleOf = dim => view.kind.shows.find(l => l.dim === dim)?.scale;

	/**
	 * La posizione unica di tutte le viste (SharedCamera del gioco): scala e centro in blocchi dell'Overworld per
	 * Overworld, overlay e Nether; l'End ha un centro suo e la scala in comune. `applied` sono i valori dati alla vista
	 * attuale, dopo i limiti dello zoom: si riprendono solo quelli cambiati da allora.
	 */
	const camera = {scale: 0, x: 0, z: 0, endX: 0, endZ: 0, applied: null};

	/** Apre una vista in un punto e dimentica le posizioni delle altre. Lo zoom resta il numero che è. */
	function openView(kind, x, z) {
		Object.assign(view, {kind, x, z});
		Object.assign(camera, {endX: 0, endZ: 0, applied: null});
		markView();
		redraw();
	}

	/** Passa a un'altra vista restando nello stesso punto del mondo, alla stessa scala. */
	function setView(kind) {
		if (kind !== view.kind) {
			captureCamera();
			view.kind = kind;
			applyCamera();
			markView();
		}
		redraw();
	}

	const unitOf = kind => kind.space === NETHER ? NETHER_SCALE : 1; // blocchi dell'Overworld per blocco della vista

	function captureCamera() {
		const unit = unitOf(view.kind);
		const old = camera.applied;
		if (view.scale !== old?.scale) {
			camera.scale = view.scale / unit;
		}
		if (view.x !== old?.x || view.z !== old?.z) {
			if (view.kind.space === END) {
				camera.endX = view.x;
				camera.endZ = view.z;
			} else {
				camera.x = view.x * unit;
				camera.z = view.z * unit;
			}
		}
	}

	function applyCamera() {
		const unit = unitOf(view.kind);
		const end = view.kind.space === END;
		view.scale = clampScale(camera.scale * unit);
		view.x = end ? camera.endX : camera.x / unit;
		view.z = end ? camera.endZ : camera.z / unit;
		camera.applied = {scale: view.scale, x: view.x, z: view.z};
	}

	const clampScale = scale => Math.min(MAX_SCALE, Math.max(MIN_SCALE, scale));

	function stopFollowing() {
		if (follow !== null) {
			follow = null;
			renderPlayers();
		}
	}

	// ---------------------------------------------------------------- tile

	const tileKey = (dim, level, x, z) => `${dim}/${level}/${x}/${z}`;

	function clearTiles() {
		generation++;
		tiles.forEach(free);
		tiles = new Map();
	}

	/** Libera le immagini di un tile. */
	function free(t) {
		t.bitmap?.close();
		t.overlay?.bitmap.close();
		t.bitmap = null;
		t.overlay = null;
	}

	/** Il tile, segnato come usato dal disegno in corso. */
	function touch(key) {
		const t = tiles.get(key);
		if (t) {
			t.drawn = draws;
			tiles.delete(key);
			tiles.set(key, t);
		}
		return t;
	}

	async function load(key) {
		let t = tiles.get(key);
		if (!t) {
			t = {bitmap: null, overlay: null, loaded: false, loading: false, stale: false, retryAt: 0, drawn: 0};
			tiles.set(key, t);
		}
		t.loading = true;
		t.stale = false; // un cambio che arriva durante la lettura lo rimette
		const mine = generation;
		requests++;
		try {
			const r = await fetch('/api/tile/' + key.split('/').map(encodeURIComponent).join('/'));
			let bitmap = null;
			if (r.status === 200) {
				bitmap = await createImageBitmap(await r.blob());
			} else if (r.status === 401) {
				if (mine === generation && running) {
					leave();
				}
			} else if (r.status !== 204) {
				throw new Error('tile ' + r.status);
			}
			if (mine === generation && tiles.get(key) === t) {
				free(t);
				t.bitmap = bitmap;
				t.loaded = true;
			} else {
				bitmap?.close();
			}
		} catch {
			t.stale = true;
			t.retryAt = performance.now() + 2000;
			setTimeout(redraw, 2050);
		}
		t.loading = false;
		requests--;
		redraw();
	}

	/**
	 * Toglie i tile meno usati oltre MAX_TILES, mai quelli dell'ultimo disegno: su uno schermo grande possono essere di
	 * più, e quelli tolti si richiederebbero al disegno dopo, senza fine.
	 */
	function evict() {
		let extra = tiles.size - MAX_TILES;
		for (const [key, t] of tiles) {
			if (extra <= 0) {
				return;
			}
			if (!t.loading && t.drawn !== draws) {
				free(t);
				tiles.delete(key);
				extra--;
			}
		}
	}

	// ---------------------------------------------------------------- disegno

	function redraw() {
		if (running && !frame) {
			frame = requestAnimationFrame(() => {
				frame = 0;
				if (running) {
					draw();
				}
			});
		}
	}

	function resize() {
		const dpr = window.devicePixelRatio || 1;
		canvas.width = Math.max(1, Math.round(canvas.clientWidth * dpr));
		canvas.height = Math.max(1, Math.round(canvas.clientHeight * dpr));
		redraw();
	}
	window.addEventListener('resize', () => running && resize());

	function draw() {
		const now = performance.now();
		const dpr = window.devicePixelRatio || 1;
		const w = canvas.width;
		const h = canvas.height;
		let moving = false;
		const followed = players.get(follow);
		if (followed) {
			if (!scaleOf(followed.dim) && viewOf(followed.dim)) {
				setView(viewOf(followed.dim));
			}
			const p = positionOf(followed, now);
			const scale = scaleOf(followed.dim) ?? 1;
			view.x = p.x * scale;
			view.z = p.z * scale;
		}
		ctx.setTransform(1, 0, 0, 1, 0, 0);
		ctx.clearRect(0, 0, w, h);
		ctx.imageSmoothingEnabled = false;
		const s = view.scale * dpr; // pixel veri per blocco
		if (ready) {
			drawTiles(w, h, s, now);
			const here = [...players.values()].filter(p => !p.hidden && scaleOf(p.dim));
			for (const p of here) { // sotto le frecce
				if (p.activity?.goalX !== undefined) {
					drawGoal(p, positionOf(p, now), w, h, s, dpr);
				}
			}
			for (const p of here) {
				const at = positionOf(p, now);
				const scale = scaleOf(p.dim);
				moving ||= at.moving;
				drawPlayer(p, at, (at.x * scale - view.x) * s + w / 2, (at.z * scale - view.z) * s + h / 2, dpr);
			}
		}
		drawMark(w, h, s, dpr);
		if (moving) {
			redraw();
		}
	}

	/**
	 * I tile della vista, dalla dimensione di sopra a quella di sotto: con `destination-over` il Nether finisce sotto
	 * quello che c'è già, quindi le tracce dell'overlay si ritagliano sul canvas stesso, prima di disegnarlo.
	 */
	function drawTiles(w, h, s, now) {
		draws++;
		prepareLeft = PREPARE_BUDGET;
		const level = Math.min(MAX_LEVEL, Math.max(0, Math.floor(Math.log2(1 / (16 * s)))));
		const both = view.kind.shows.length > 1;
		const inset = Math.round(overlay.inset * 100) / 100; // come TilePipelines
		const thin = both && inset < 1; // a grandezza piena il gioco non usa lo shader delle tracce
		const cell = 16 * 2 ** level * s; // pixel veri per cella dell'Overworld
		const missing = [];
		const joined = new Set(); // i tile del Nether già disegnati insieme a quelli dell'Overworld
		for (const {dim, scale} of view.kind.shows) {
			// La stessa zona con i tile di questa dimensione: `scale` blocchi della vista per blocco (ChunkLayerStyle).
			const grid = tileGrid(Math.max(0, level - Math.log2(scale)), scale, w, h, s);
			if (both && dim === NETHER) {
				ctx.globalCompositeOperation = 'destination-over';
				ctx.globalAlpha = overlay.alpha;
				drawDim(dim, grid, {solid: false, join: false, joined, missing, now});
			} else {
				// Dal livello 3 i tile delle due dimensioni hanno le stesse celle: una sola immagine per tutti e due.
				drawDim(dim, grid, {solid: thin && cell < MIN_CELL, join: both && level >= 3, joined, missing, now});
				if (thin) {
					trim(grid, cell, inset, w, h);
				}
			}
		}
		ctx.globalCompositeOperation = 'source-over';
		ctx.globalAlpha = 1;
		missing.sort((a, b) => a.d - b.d);
		for (const m of missing) {
			if (requests >= MAX_REQUESTS) {
				break;
			}
			load(m.key);
		}
		evict();
	}

	/**
	 * I tile di un livello che toccano lo schermo: il primo e i bordi in pixel veri di tutti, arrotondati uguali per i
	 * tile vicini, così non ci sono fessure.
	 */
	function tileGrid(level, scale, w, h, s) {
		const span = TILE * 16 * 2 ** level * scale; // blocchi della vista per tile
		const axis = (center, size) => {
			const from = center - size / 2 / s;
			const first = Math.floor(from / span);
			const last = Math.floor((from + size / s) / span);
			const edges = [];
			for (let t = first; t <= last + 1; t++) {
				edges.push(Math.round((t * span - from) * s));
			}
			return {first, edges};
		};
		return {level, span, x: axis(view.x, w), z: axis(view.z, h)};
	}

	/**
	 * Disegna i tile di una dimensione e aggiunge a `missing` quelli da chiedere, con la distanza dal centro.
	 * `solid`: celle opache; `join`: ogni tile insieme a quello del Nether che ha sotto, segnato in `joined`.
	 */
	function drawDim(dim, {level, span, x, z}, {solid, join, joined, missing, now}) {
		for (let j = 0; j < z.edges.length - 1; j++) {
			for (let i = 0; i < x.edges.length - 1; i++) {
				const tx = x.first + i;
				const tz = z.first + j;
				const key = tileKey(dim, level, tx, tz);
				const t = touch(key);
				if (!t || (!t.loading && (t.stale || !t.loaded) && now >= t.retryAt)) {
					missing.push({key, d: Math.hypot((tx + 0.5) * span - view.x, (tz + 0.5) * span - view.z)});
				}
				const px = x.edges[i];
				const pz = z.edges[j];
				const pw = x.edges[i + 1] - px;
				const ph = z.edges[j + 1] - pz;
				if (!t?.loaded) {
					drawCoarser(dim, level, tx, tz, solid, px, pz, pw, ph);
				} else if (t.bitmap && !joined.has(key)) {
					const nether = join ? tileKey(NETHER, level - 3, tx, tz) : null;
					const below = tiles.get(nether)?.bitmap ?? null;
					const image = solid || below ? prepare(t, solid, below) : t.bitmap;
					if (image && below) {
						joined.add(nether);
					}
					ctx.drawImage(image ?? t.bitmap, px, pz, pw, ph);
				}
			}
		}
	}

	/** Finché un tile non arriva si vede la sua parte di uno meno dettagliato già in memoria. */
	function drawCoarser(dim, level, tx, tz, solid, px, pz, pw, ph) {
		for (let up = 1; level + up <= MAX_LEVEL; up++) {
			const key = tileKey(dim, level + up, tx >> up, tz >> up);
			if (tiles.get(key)?.loaded) {
				const t = touch(key);
				const part = TILE >> up;
				if (t.bitmap && part >= 1) {
					ctx.drawImage((solid ? prepare(t, true, null) : null) ?? t.bitmap, (tx & (1 << up) - 1) * part,
						(tz & (1 << up) - 1) * part, part, part, px, pz, pw, ph);
				}
				return;
			}
		}
	}

	let prepareLeft = 0; // conta solo il tempo passato a preparare: così ogni disegno ne prepara almeno una

	/**
	 * L'immagine di un tile dell'Overworld per l'overlay: celle opache se `solid`, sopra l'immagine `below` del Nether se
	 * c'è. Si prepara al primo uso e si tiene con il tile. null se il tempo di questo disegno è finito (al passaggio
	 * all'overlay servono tutte insieme): si continua al prossimo.
	 */
	function prepare(t, solid, below) {
		const alpha = below ? overlay.alpha : 1;
		const old = t.overlay;
		if (old && old.solid === solid && old.below === below && old.alpha === alpha) {
			return old.bitmap;
		}
		if (prepareLeft <= 0) {
			redraw();
			return null;
		}
		const from = performance.now();
		const c = new OffscreenCanvas(TILE, TILE).getContext('2d', {willReadFrequently: true});
		c.drawImage(t.bitmap, 0, 0);
		if (solid) {
			const image = c.getImageData(0, 0, TILE, TILE);
			for (let i = 3; i < image.data.length; i += 4) {
				if (image.data[i]) {
					image.data[i] = 255;
				}
			}
			c.putImageData(image, 0, 0);
		}
		if (below) {
			c.globalCompositeOperation = 'destination-over';
			c.globalAlpha = alpha;
			c.drawImage(below, 0, 0);
		}
		old?.bitmap.close();
		t.overlay = {bitmap: c.canvas.transferToImageBitmap(), solid, below, alpha};
		prepareLeft -= performance.now() - from;
		return t.overlay.bitmap;
	}

	const strip = document.createElement('canvas').getContext('2d');

	/**
	 * Riduce le celle già disegnate al quadrato centrale di lato `inset`, con la regola di tile_inset.fsh: un pixel resta
	 * se tocca quel quadrato, quindi ogni cella ne ha almeno uno. Righe e colonne sono indipendenti: due strisce di un
	 * pixel con quello che va tolto, stirate su tutto lo schermo e contate dai bordi dei tile, come le celle.
	 */
	function trim(grid, cell, inset, w, h) {
		const reach = (inset + 1 / cell) / 2;
		if (reach > 0.5) {
			return; // restano tutti
		}
		ctx.globalCompositeOperation = 'destination-out'; // 'destination-in' è più lento: passa da un livello intero
		for (const [{edges}, size, sw, sh] of [[grid.x, w, w, 1], [grid.z, h, 1, h]]) {
			const image = new ImageData(sw, sh);
			for (let i = 0; i < edges.length - 1; i++) {
				const cells = TILE / (edges[i + 1] - edges[i]);
				for (let p = Math.max(0, edges[i]); p < Math.min(size, edges[i + 1]); p++) {
					const u = (p + 0.5 - edges[i]) * cells;
					image.data[p * 4 + 3] = Math.abs(u - Math.floor(u) - 0.5) < reach ? 0 : 255;
				}
			}
			strip.canvas.width = sw;
			strip.canvas.height = sh;
			strip.putImageData(image, 0, 0);
			ctx.drawImage(strip.canvas, 0, 0, w, h);
		}
	}

	const playerColor = p => p.self ? '#ffffff' : '#ffa23c';

	/** Il goal corrente (centro del blocco) e la linea tratteggiata dal giocatore. */
	function drawGoal(p, at, w, h, s, dpr) {
		const scale = scaleOf(p.dim);
		const x0 = (at.x * scale - view.x) * s + w / 2;
		const y0 = (at.z * scale - view.z) * s + h / 2;
		const x1 = ((p.activity.goalX + 0.5) * scale - view.x) * s + w / 2;
		const y1 = ((p.activity.goalZ + 0.5) * scale - view.z) * s + h / 2;
		ctx.save();
		ctx.lineCap = 'butt';
		const part = clip(x0, y0, x1, y1, w, h);
		if (part) {
			for (const [color, width] of [['rgba(0, 0, 0, 0.6)', 3.5], [playerColor(p), 1.5]]) {
				ctx.beginPath();
				ctx.moveTo(part[0], part[1]);
				ctx.lineTo(part[2], part[3]);
				ctx.setLineDash([7 * dpr, 6 * dpr]);
				ctx.strokeStyle = color;
				ctx.lineWidth = width * dpr;
				ctx.stroke();
			}
		}
		const m = 20 * dpr;
		if (x1 > -m && y1 > -m && x1 < w + m && y1 < h + m) {
			ctx.setLineDash([]);
			ctx.beginPath();
			ctx.arc(x1, y1, 6 * dpr, 0, 2 * Math.PI);
			ctx.strokeStyle = '#000000';
			ctx.lineWidth = 5 * dpr;
			ctx.stroke();
			ctx.strokeStyle = playerColor(p);
			ctx.lineWidth = 2.5 * dpr;
			ctx.stroke();
		}
		ctx.restore();
	}

	/** Il pezzo di segmento sullo schermo: un tratteggio lungo milioni di pixel bloccherebbe il browser. */
	function clip(x0, y0, x1, y1, w, h) {
		let from = 0;
		let to = 1;
		const dx = x1 - x0;
		const dy = y1 - y0;
		for (const [d, q] of [[-dx, x0], [dx, w - x0], [-dy, y0], [dy, h - y0]]) {
			if (d === 0) {
				if (q < 0) {
					return null;
				}
			} else if (d < 0) {
				from = Math.max(from, q / d);
			} else {
				to = Math.min(to, q / d);
			}
		}
		return from < to ? [x0 + from * dx, y0 + from * dy, x0 + to * dx, y0 + to * dy] : null;
	}

	function drawPlayer(p, at, x, y, dpr) {
		if (x < -40 * dpr || y < -40 * dpr || x > canvas.width + 40 * dpr || y > canvas.height + 40 * dpr) {
			return;
		}
		ctx.save();
		ctx.translate(x, y);
		ctx.scale(dpr, dpr);
		ctx.save();
		ctx.rotate((at.yaw + 180) * Math.PI / 180); // yaw 0 = sud, 90 = ovest; la freccia disegnata punta a nord
		ctx.beginPath();
		ctx.moveTo(0, -9);
		ctx.lineTo(7, 8);
		ctx.lineTo(0, 4);
		ctx.lineTo(-7, 8);
		ctx.closePath();
		ctx.fillStyle = playerColor(p);
		ctx.strokeStyle = '#000000';
		ctx.lineWidth = 1.5;
		ctx.fill();
		ctx.stroke();
		ctx.restore();
		ctx.font = '12px system-ui, sans-serif';
		ctx.textAlign = 'center';
		ctx.lineWidth = 3;
		ctx.strokeStyle = 'rgba(0, 0, 0, 0.8)';
		ctx.strokeText(p.name, 0, -15);
		ctx.fillStyle = '#ffffff';
		ctx.fillText(p.name, 0, -15);
		ctx.restore();
	}

	/** Il punto scritto nel modulo del goal (centro del blocco), finché è aperto. */
	function drawMark(w, h, s, dpr) {
		const scale = goalKind && scaleOf(goalKind.space);
		const x = $('goal-x').valueAsNumber;
		const z = $('goal-z').valueAsNumber;
		if (!scale || Number.isNaN(x) || Number.isNaN(z)) {
			return;
		}
		const cx = ((x + 0.5) * scale - view.x) * s + w / 2;
		const cy = ((z + 0.5) * scale - view.z) * s + h / 2;
		ctx.save();
		ctx.beginPath();
		for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) { // un mirino, col blocco libero in mezzo
			ctx.moveTo(cx + dx * 4 * dpr, cy + dy * 4 * dpr);
			ctx.lineTo(cx + dx * 13 * dpr, cy + dy * 13 * dpr);
		}
		for (const [color, width] of [['#000000', 5], ['#5ad1ff', 2.5]]) {
			ctx.strokeStyle = color;
			ctx.lineWidth = width * dpr;
			ctx.stroke();
		}
		ctx.restore();
	}

	// ---------------------------------------------------------------- nuovo goal (WP-139)

	let goalKind = null; // la vista in cui si è aperto il modulo: le coordinate restano sue; null = chiuso
	let goalForm = 0; // cambia a ogni apertura: un esito in ritardo non chiude il modulo di un altro goal
	let startTouched = false; // la casella l'ha cambiata chi guarda: non segue più lo stato del giocatore
	let sending = false;
	let lastPlayer = null; // l'ultimo a cui si è mandato un goal
	let resultTimer = 0;

	/** Apre il modulo per il punto `at` (blocchi della vista), al posto di quello eventualmente aperto. */
	function openGoal(at) {
		if (!ready) {
			return;
		}
		goalKind = view.kind;
		goalForm++;
		startTouched = false;
		$('goal-x').value = Math.floor(at.x);
		$('goal-z').value = Math.floor(at.z);
		$('goal-space').textContent = goalKind.shows.length > 1 ? page('send.overlay') : dimName(goalKind.space);
		const select = $('goal-player');
		select.replaceChildren();
		renderGoal();
		select.value = [follow, lastPlayer].find(id => players.has(id)) ?? (players.size === 1 ? [...players.keys()][0] : '');
		if (!sending) {
			say('');
		}
		$('goal-form').hidden = false;
		renderGoal();
		select.focus();
		redraw();
	}

	function closeGoal() {
		if (goalKind) {
			goalKind = null;
			$('goal-form').hidden = true;
			$('goal-player').replaceChildren();
			canvas.focus();
			redraw();
		}
	}

	/** Riallinea il modulo aperto ai giocatori di adesso, senza toccare quello che è già stato scelto o scritto. */
	function renderGoal() {
		if (!goalKind) {
			return;
		}
		const select = $('goal-player');
		const options = new Map([...select.options].map(o => [o.value, o]));
		if (!options.has('')) {
			select.append(new Option(page('send.choose'), ''));
		}
		for (const p of players.values()) {
			let o = options.get(p.id);
			if (!o) {
				o = new Option('', p.id);
				select.append(o);
			}
			set(o, p.self ? page('you', p.name) : p.name);
			options.delete(p.id);
		}
		options.forEach((o, id) => { // quello scelto resta anche se è uscito: non si passa da soli a un altro
			if (id !== '' && id !== select.value) {
				o.remove();
			}
		});
		const p = players.get(select.value);
		const state = p?.activity?.state;
		// running e waiting: la navigazione è già attiva
		$('goal-start-row').hidden = !p || state === 'running' || state === 'waiting';
		if (!startTouched) {
			$('goal-start').checked = state === 'idle';
		}
		const sameQueue = p && (p.hidden || goalKind.shows.length > 1 || p.dim === goalKind.space);
		$('goal-follower').hidden = !(sameQueue && p.activity?.kind === 'trail_follow');
		$('goal-add').disabled = sending;
	}

	/** L'esito, annunciato anche dagli screen reader; a modulo chiuso sparisce da solo. */
	function say(message, error = false) {
		clearTimeout(resultTimer);
		const r = $('goal-result');
		r.textContent = message;
		r.classList.toggle('error', error);
		if (message && !goalKind && !sending) {
			resultTimer = setTimeout(() => say(''), RESULT_TIME);
		}
	}

	$('goal-form').addEventListener('submit', async e => {
		e.preventDefault();
		if (sending) {
			return;
		}
		const id = $('goal-player').value;
		const name = players.get(id)?.name ?? $('goal-player').selectedOptions[0].textContent;
		const body = {
			player: id,
			space: goalKind.shows.length > 1 ? 'overlay' : goalKind.space,
			x: $('goal-x').valueAsNumber,
			z: $('goal-z').valueAsNumber,
			start: !$('goal-start-row').hidden && $('goal-start').checked,
		};
		const mine = epoch;
		const form = goalForm;
		const pressed = document.activeElement === $('goal-add'); // spegnendolo perde il fuoco
		lastPlayer = id;
		sending = true;
		renderGoal();
		say(page('send.wait'));
		let message;
		let added = false;
		try {
			const r = await fetch('/api/goal', {
				method: 'POST',
				headers: {'Content-Type': 'application/json'},
				body: JSON.stringify(body),
			});
			if (mine !== epoch) {
				return;
			}
			if (r.status === 401) {
				leave();
				return;
			}
			const answer = r.ok ? await r.json() : null;
			if (mine !== epoch) {
				return;
			}
			added = answer?.result === 'added';
			message = answer ? resultText(name, answer) : r.status === 429 ? page('result.toomany')
				: r.status === 503 ? page('error.network') : page('result.refused', name);
		} catch {
			if (mine !== epoch) {
				return;
			}
			message = page('result.timeout', name); // caduta la connessione: non si sa se il goal è arrivato
		}
		sending = false;
		if (added && form === goalForm) {
			closeGoal();
		}
		renderGoal();
		if (pressed && goalKind && document.activeElement === document.body) {
			$('goal-add').focus();
		}
		say(message, !added);
	});

	function resultText(name, a) {
		switch (a.result) {
			case 'added': {
				const parts = [page('result.added', name)];
				if (a.queue) { // di un giocatore nascosto si sa solo che è in coda
					parts.push(page('result.queue', a.position, dimName(a.queue)));
					parts.push(a.when === 'now' ? (a.position > 1 ? page('result.after') : page('result.now'))
						: a.when === 'on_enter' ? page('result.enter') : page('result.paused'));
					if (a.followerStopped) {
						parts.push(page('result.follower'));
					}
				}
				return parts.join(' · ');
			}
			case 'disabled': return page('result.disabled', name);
			case 'not_ready': return page('result.notready', name);
			case 'wrong_dim': return page('result.wrongdim', name);
			case 'too_many': return page('result.toomany');
			case 'gone': return page('result.gone', name);
			case 'timeout': return page('result.timeout', name);
			default: return page('result.refused', name);
		}
	}

	$('goal-cancel').addEventListener('click', () => {
		closeGoal();
		if (!sending) {
			say('');
		}
	});
	document.addEventListener('keydown', e => {
		if (e.key === 'Escape' && goalKind) {
			e.preventDefault();
			$('goal-cancel').click();
		}
	});
	$('goal-player').addEventListener('change', () => {
		startTouched = false;
		renderGoal();
	});
	$('goal-start').addEventListener('change', () => {
		startTouched = true;
	});
	for (const id of ['goal-x', 'goal-z']) {
		$(id).addEventListener('input', redraw);
	}
	canvas.addEventListener('keydown', e => {
		if (e.key === 'Enter') { // da tastiera: il centro della mappa, poi si scrivono le coordinate
			e.preventDefault();
			openGoal({x: view.x, z: view.z});
		}
	});

	// ---------------------------------------------------------------- mouse e dita

	const pointers = new Map();

	/** Il punto sotto un pixel della pagina, in blocchi della dimensione delle coordinate della vista (`kind.space`). */
	function blockAt(cx, cy) {
		const r = canvas.getBoundingClientRect();
		return {
			x: view.x + (cx - r.left - r.width / 2) / view.scale,
			z: view.z + (cy - r.top - r.height / 2) / view.scale,
		};
	}

	/** Zoom che tiene fermo il blocco sotto (cx, cy); mentre si segue un giocatore, il centro. */
	function zoom(factor, cx, cy) {
		const before = blockAt(cx, cy);
		view.scale = clampScale(view.scale * factor);
		if (follow === null) {
			const after = blockAt(cx, cy);
			view.x += before.x - after.x;
			view.z += before.z - after.z;
		}
		redraw();
	}

	/** Le coordinate di un punto della vista; nell'overlay per tutte e due le dimensioni, come la barra del gioco. */
	function coordsText({x, z}) {
		const shows = view.kind.shows;
		return shows.length === 1 ? coords(x, z)
			: shows.map(({dim, scale}) => `${dimName(dim)}: ${coords(x / scale, z / scale)}`).join(' · ');
	}

	canvas.addEventListener('wheel', e => {
		e.preventDefault();
		const pixels = e.deltaY * (e.deltaMode === 1 ? 33 : e.deltaMode === 2 ? 400 : 1);
		zoom(2 ** (-Math.max(-300, Math.min(300, pixels)) / 200), e.clientX, e.clientY);
	}, {passive: false});

	let press = null; // il dito fermo che sta per aprire il modulo: {id, x, y, timer}

	function cancelPress() {
		clearTimeout(press?.timer);
		press = null;
	}

	function finishPress() {
		const {x, y} = press;
		cancelPress();
		openGoal(blockAt(x, y));
	}

	// Il tocco lungo di Android arriva anche come contextmenu, quello di iOS no: per le dita conta il timer.
	canvas.addEventListener('contextmenu', e => {
		e.preventDefault();
		if (press) {
			finishPress();
		} else if (pointers.size === 0) {
			openGoal(blockAt(e.clientX, e.clientY));
		}
	});

	canvas.addEventListener('pointerdown', e => {
		if (e.pointerType === 'mouse' && e.button === 2) {
			return; // apre il modulo, non trascina
		}
		cancelPress();
		if (e.pointerType !== 'mouse' && pointers.size === 0) {
			press = {id: e.pointerId, x: e.clientX, y: e.clientY, timer: setTimeout(finishPress, LONG_PRESS)};
		}
		canvas.setPointerCapture(e.pointerId);
		pointers.set(e.pointerId, {x: e.clientX, y: e.clientY});
		canvas.classList.add('dragging');
	});

	canvas.addEventListener('pointermove', e => {
		if (e.pointerType === 'mouse') {
			$('coords').textContent = coordsText(blockAt(e.clientX, e.clientY));
		}
		const p = pointers.get(e.pointerId);
		if (!p) {
			return;
		}
		if (press && Math.hypot(e.clientX - press.x, e.clientY - press.y) >= PRESS_SLOP) {
			cancelPress();
		}
		const old = [...pointers.values()].map(q => ({...q}));
		p.x = e.clientX;
		p.y = e.clientY;
		const now = [...pointers.values()];
		if (now.length > 2) {
			return;
		}
		const middle = l => ({x: l.reduce((a, q) => a + q.x, 0) / l.length, y: l.reduce((a, q) => a + q.y, 0) / l.length});
		const a = middle(old);
		const b = middle(now);
		if (a.x !== b.x || a.y !== b.y) {
			if (now.length === 1) {
				stopFollowing();
			}
			view.x -= (b.x - a.x) / view.scale;
			view.z -= (b.y - a.y) / view.scale;
		}
		if (now.length === 2) {
			const d0 = Math.hypot(old[0].x - old[1].x, old[0].y - old[1].y);
			const d1 = Math.hypot(now[0].x - now[1].x, now[0].y - now[1].y);
			if (d0 > 0 && d1 > 0) {
				zoom(d1 / d0, b.x, b.y);
			}
		}
		redraw();
	});

	const release = e => {
		cancelPress();
		pointers.delete(e.pointerId);
		canvas.classList.toggle('dragging', pointers.size > 0);
	};
	canvas.addEventListener('pointerup', release);
	canvas.addEventListener('pointercancel', release);
	canvas.addEventListener('pointerleave', () => {
		$('coords').textContent = '';
	});

	// ---------------------------------------------------------------- avvio

	async function start() {
		try {
			const r = await (await fetch('/api/strings')).json();
			strings = r.strings;
			document.documentElement.lang = r.lang;
			document.title = page('title');
			for (const e of document.querySelectorAll('[data-text]')) {
				e.textContent = text('console.' + e.dataset.text);
			}
			for (const e of document.querySelectorAll('[data-label]')) {
				e.setAttribute('aria-label', text('console.' + e.dataset.label));
			}
			if (r.session) {
				enter();
			} else {
				$('login').hidden = false;
				$('token').focus();
			}
		} catch {
			setTimeout(start, 2000);
		}
	}
	start();
})();
