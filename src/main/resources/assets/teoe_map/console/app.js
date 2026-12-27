// Console web di tEoE Map (WP-134): sola lettura, nessuna libreria. I dati vengono solo dall'istanza che serve la pagina.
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
	const DIMS = ['minecraft:overworld', 'minecraft:the_nether', 'minecraft:the_end'];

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
	const view = {dim: DIMS[0], x: 0, z: 0, scale: 0.25}; // centro in blocchi, pixel CSS per blocco

	let tiles = new Map(); // chiave → {bitmap, loaded, loading, stale, retryAt}, dal meno usato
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
			if (!centered) {
				centered = true;
				const self = s.players.find(p => p.self && !p.hidden);
				view.x = self ? self.x : 0;
				view.z = self ? self.z : 0;
				setDim(self && DIMS.includes(self.dim) ? self.dim : DIMS[0]);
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
		$('views').replaceChildren(...DIMS.map(dim => {
			const b = document.createElement('button');
			b.type = 'button';
			b.dataset.dim = dim;
			b.textContent = dimName(dim);
			b.setAttribute('aria-pressed', String(dim === view.dim));
			b.addEventListener('click', () => {
				stopFollowing();
				setDim(dim);
			});
			return b;
		}));
	}

	function setDim(dim) {
		view.dim = dim;
		for (const b of $('views').children) {
			b.setAttribute('aria-pressed', String(b.dataset.dim === dim));
		}
		redraw();
	}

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
		tiles.forEach(t => t.bitmap?.close());
		tiles = new Map();
	}

	/** Il tile, segnato come usato adesso. */
	function touch(key) {
		const t = tiles.get(key);
		if (t) {
			tiles.delete(key);
			tiles.set(key, t);
		}
		return t;
	}

	async function load(key) {
		let t = tiles.get(key);
		if (!t) {
			t = {bitmap: null, loaded: false, loading: false, stale: false, retryAt: 0};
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
				t.bitmap?.close();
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

	function evict() {
		for (const [key, t] of tiles) {
			if (tiles.size <= MAX_TILES) {
				return;
			}
			if (!t.loading) {
				t.bitmap?.close();
				tiles.delete(key);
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
			const p = positionOf(followed, now);
			view.x = p.x;
			view.z = p.z;
			if (followed.dim !== view.dim && DIMS.includes(followed.dim)) {
				setDim(followed.dim);
			}
		}
		ctx.setTransform(1, 0, 0, 1, 0, 0);
		ctx.clearRect(0, 0, w, h);
		ctx.imageSmoothingEnabled = false;
		const s = view.scale * dpr; // pixel veri per blocco
		if (ready) {
			drawTiles(w, h, s, now);
			const here = [...players.values()].filter(p => !p.hidden && p.dim === view.dim);
			for (const p of here) { // sotto le frecce
				if (p.activity?.goalX !== undefined) {
					drawGoal(p, positionOf(p, now), w, h, s, dpr);
				}
			}
			for (const p of here) {
				const at = positionOf(p, now);
				moving ||= at.moving;
				drawPlayer(p, at, (at.x - view.x) * s + w / 2, (at.z - view.z) * s + h / 2, dpr);
			}
		}
		if (moving) {
			redraw();
		}
	}

	function drawTiles(w, h, s, now) {
		const chunksPerPixel = 1 / (16 * s);
		const level = Math.min(MAX_LEVEL, Math.max(0, Math.floor(Math.log2(chunksPerPixel))));
		const span = TILE * 16 * 2 ** level; // blocchi per tile
		const left = view.x - w / 2 / s;
		const top = view.z - h / 2 / s;
		const x0 = Math.floor(left / span);
		const z0 = Math.floor(top / span);
		const x1 = Math.floor((left + w / s) / span);
		const z1 = Math.floor((top + h / s) / span);
		const missing = [];
		for (let tz = z0; tz <= z1; tz++) {
			for (let tx = x0; tx <= x1; tx++) {
				const key = tileKey(view.dim, level, tx, tz);
				const t = touch(key);
				if (!t || (!t.loading && (t.stale || !t.loaded) && now >= t.retryAt)) {
					missing.push({key, d: Math.hypot((tx + 0.5) * span - view.x, (tz + 0.5) * span - view.z)});
				}
				// bordi arrotondati uguali per i tile vicini: niente fessure
				const px = Math.round((tx * span - left) * s);
				const pz = Math.round((tz * span - top) * s);
				const pw = Math.round(((tx + 1) * span - left) * s) - px;
				const ph = Math.round(((tz + 1) * span - top) * s) - pz;
				if (t?.loaded) {
					if (t.bitmap) {
						ctx.drawImage(t.bitmap, px, pz, pw, ph);
					}
				} else {
					drawCoarser(level, tx, tz, px, pz, pw, ph);
				}
			}
		}
		missing.sort((a, b) => a.d - b.d);
		for (const m of missing) {
			if (requests >= MAX_REQUESTS) {
				break;
			}
			load(m.key);
		}
		evict();
	}

	/** Finché un tile non arriva si vede la sua parte di uno meno dettagliato già in memoria. */
	function drawCoarser(level, tx, tz, px, pz, pw, ph) {
		for (let up = 1; level + up <= MAX_LEVEL; up++) {
			const t = tiles.get(tileKey(view.dim, level + up, tx >> up, tz >> up));
			if (t?.loaded) {
				const part = TILE >> up;
				if (t.bitmap && part >= 1) {
					ctx.drawImage(t.bitmap, (tx & (1 << up) - 1) * part, (tz & (1 << up) - 1) * part, part, part,
						px, pz, pw, ph);
				}
				return;
			}
		}
	}

	const playerColor = p => p.self ? '#ffffff' : '#ffa23c';

	/** Il goal corrente (centro del blocco) e la linea tratteggiata dal giocatore. */
	function drawGoal(p, at, w, h, s, dpr) {
		const x0 = (at.x - view.x) * s + w / 2;
		const y0 = (at.z - view.z) * s + h / 2;
		const x1 = (p.activity.goalX + 0.5 - view.x) * s + w / 2;
		const y1 = (p.activity.goalZ + 0.5 - view.z) * s + h / 2;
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

	// ---------------------------------------------------------------- mouse e dita

	const pointers = new Map();

	/** Il blocco sotto un punto della pagina. */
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
		view.scale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, view.scale * factor));
		if (follow === null) {
			const after = blockAt(cx, cy);
			view.x += before.x - after.x;
			view.z += before.z - after.z;
		}
		redraw();
	}

	canvas.addEventListener('wheel', e => {
		e.preventDefault();
		const pixels = e.deltaY * (e.deltaMode === 1 ? 33 : e.deltaMode === 2 ? 400 : 1);
		zoom(2 ** (-Math.max(-300, Math.min(300, pixels)) / 200), e.clientX, e.clientY);
	}, {passive: false});

	canvas.addEventListener('pointerdown', e => {
		canvas.setPointerCapture(e.pointerId);
		pointers.set(e.pointerId, {x: e.clientX, y: e.clientY});
		canvas.classList.add('dragging');
	});

	canvas.addEventListener('pointermove', e => {
		if (e.pointerType === 'mouse') {
			const b = blockAt(e.clientX, e.clientY);
			$('coords').textContent = coords(b.x, b.z);
		}
		const p = pointers.get(e.pointerId);
		if (!p) {
			return;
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
