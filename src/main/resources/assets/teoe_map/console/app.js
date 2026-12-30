// Console web di tEoE Map (WP-134), nessuna libreria. Mostra le code del giocatore scelto (WP-149) e gli manda i comandi del Goal Manager (WP-150). I dati vengono solo dall'istanza che serve la pagina.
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
	const PRESS_SLOP = 8; // pixel oltre cui mouse e dito trascinano: entro, è un click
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
	let selected = null; // il giocatore di cui si vedono le code (WP-149): c'è sempre, tranne prima del primo stato
	let follow = null; // quello scelto, se la mappa lo segue
	let queues = null; // le sue code: {id, version, omitted, list: [{dim, tasks}]}
	let queuesBusy = false;
	let centered = false;
	let overlay = {alpha: 1, inset: 1}; // aspetto della vista overlay, dalla config del gioco
	let defaults = {turns: 5, spiralGap: 8, rowGap: 16}; // da dove partono i campi degli strumenti, dalla config del gioco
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
		paintBackdrop(); // più tenue che dietro all'accesso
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
		selected = null;
		follow = null;
		queues = null;
		cursor = -1;
		ready = false;
		server = '';
		failures = 0;
		closeGoal();
		pending.clear();
		resetArea();
		say('');
		sending = false;
		renderPlayers();
		renderQueues();
		$('coords').textContent = '';
		$('banner').hidden = true;
		ctx.setTransform(1, 0, 0, 1, 0, 0);
		ctx.clearRect(0, 0, canvas.width, canvas.height);
		$('app').hidden = true;
		$('login').hidden = false;
		$('token').focus();
		paintBackdrop();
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
			wake();
		}
	});

	function apply(s) {
		server = s.server;
		ready = s.ready;
		overlay = s.overlay;
		defaults = s.defaults;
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
			updateArea(s);
			updateQueues();
			if (!centered) {
				centered = true;
				const self = s.players.find(p => p.self && !p.hidden);
				openView(viewOf(self?.dim) ?? VIEWS[0], self ? self.x : 0, self ? self.z : 0);
				showTitle();
			}
		}
		showBanner();
		renderPlayers();
		renderQueues();
		redraw();
	}

	function showBanner() {
		const b = $('banner');
		b.textContent = failures > 0 ? page('lost') : ready ? '' : page('loading');
		b.hidden = b.textContent === '';
	}

	// ---------------------------------------------------------------- giocatori

	let selectedName = ''; // anche dopo che è uscito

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
		// Mentre cambia mondo manca anche quello dell'istanza: si aspetta che torni, senza passare a un altro.
		const self = list.find(p => p.self);
		if (!players.has(selected) && self) {
			if (selected !== null) {
				closeGoal(); // era per lui: non si passa da soli a un altro
				say(page('queues.gone', selectedName), true);
			}
			selected = self.id;
		}
		selectedName = players.get(selected)?.name ?? selectedName;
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
		arrange(ul, [...players.values()].map(p => {
			const li = rows.get(p.id) ?? playerRow(p.id);
			fillRow(li, p);
			return li;
		}));
	}

	/** I figli di `parent` diventano `wanted`: si spostano solo quelli fuori posto, senza perdere il fuoco. */
	function arrange(parent, wanted) {
		const focused = document.activeElement;
		const keep = new Set(wanted);
		for (const e of [...parent.children]) { // prima si toglie: finita la prima riga, le altre sono già a posto
			if (!keep.has(e)) {
				e.remove();
			}
		}
		wanted.forEach((e, i) => {
			if (parent.children[i] !== e) {
				parent.insertBefore(e, parent.children[i] ?? null);
			}
		});
		if (document.activeElement !== focused && parent.contains(focused)) {
			focused.focus({preventScroll: true});
		}
	}

	function playerRow(id) {
		const li = document.createElement('li');
		li.dataset.id = id;
		const b = document.createElement('button');
		b.type = 'button';
		b.append(span('name'), span('detail'), span('detail doing'), span('detail left'));
		b.addEventListener('click', () => {
			const p = players.get(id);
			if (!p) {
				return;
			}
			// Il primo click lo sceglie e lo segue, un altro smette di seguirlo: scelto resta.
			follow = follow === id || p.hidden || !DIMS.includes(p.dim) ? null : id;
			selected = id;
			selectedName = p.name;
			updateQueues();
			renderPlayers();
			renderQueues();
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
		li.classList.toggle('following', follow === p.id);
		li.classList.toggle('self', p.self);
		li.classList.toggle('unseen', Boolean(p.hidden));
		b.style.setProperty('--yaw', `${Math.round((p.yaw ?? 180) + 180)}deg`); // come drawPlayer
		b.setAttribute('aria-pressed', String(selected === p.id));
		b.title = shown ? page(follow === p.id ? 'following' : 'follow') : page('select');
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
		doing.push(taskName(a));
		const left = [];
		if (a.goalHidden) {
			left.push(page('goal.hidden'));
		}
		if (a.kind !== 'trail_follow' || a.tasks > 1) { // quanti goal ha una trail non si sa
			left.push(goalCount(a.goals));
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

	/** L'etichetta di un'azione o, se manca (area nascosta), il suo tipo. */
	function taskName({kind, label}) {
		const key = kind === 'trail_follow' ? 'action.nav_follow' : 'nav.kind.' + kind;
		return label || (strings['teoe_map.' + key] ? text(key) : page('kind.other'));
	}

	const goalCount = n => n === 1 ? page('goal') : page('goals', group(n));

	function set(element, value) {
		if (element.textContent !== value) {
			element.textContent = value;
		}
	}

	// ---------------------------------------------------------------- code (WP-149)

	/**
	 * Allinea le code del giocatore scelto allo stato: se la versione è un'altra le richiede, altrimenti le fa solo
	 * avanzare, togliendo le azioni prima di quella in testa.
	 */
	function updateQueues() {
		const now = players.get(selected)?.queues;
		if (!now || queues?.id !== selected) {
			queues = null;
		}
		if (!now) {
			return;
		}
		if (queues?.version !== now.version) {
			fetchQueues(selected); // intanto restano quelle di prima
			return;
		}
		for (const q of queues.list) {
			const [id, index] = now.heads[q.dim] ?? [null, 0];
			const at = id === null ? q.tasks.length : q.tasks.findIndex(t => t.id === id);
			if (at > 0) {
				q.tasks.splice(0, at);
			}
			if (q.tasks[0]?.id === id) {
				q.tasks[0].current = Math.max(q.tasks[0].current, index);
			}
		}
	}

	async function fetchQueues(id) {
		if (queuesBusy) {
			return; // al prossimo stato si riguarda
		}
		queuesBusy = true;
		const mine = epoch;
		try {
			const r = await fetch('/api/queues?player=' + encodeURIComponent(id));
			const body = r.ok ? await r.json() : null;
			if (mine === epoch) {
				if (r.status === 401) {
					leave();
				} else if (body?.hidden && id === selected) {
					queues = null; // entrato in un'area nascosta dopo l'ultimo stato
				} else if (body && id === selected) {
					queues = {id, version: body.version, omitted: body.omitted, list: body.queues.map(readQueue)};
					if (players.get(id)?.queues?.version === body.version) {
						updateQueues(); // lo stato può essere più avanti
					}
				}
			}
		} catch {
			// si riprova al prossimo stato
		}
		queuesBusy = false;
		if (mine === epoch && running) {
			if (id !== selected) {
				updateQueues(); // intanto si è scelto un altro
			}
			renderQueues();
			redraw();
		}
	}

	const BLOCK = 64; // goal per riquadro: quelli fuori dallo schermo si saltano insieme

	/** I goal in due array, NaN per quelli in un'area nascosta, col riquadro di ogni blocco (più il goal dopo). */
	function readQueue({dim, tasks}) {
		return {dim, tasks: tasks.map(t => {
			const n = t.goals.length / 2;
			const xs = new Float64Array(n);
			const zs = new Float64Array(n);
			for (let i = 0; i < n; i++) {
				xs[i] = t.goals[2 * i] ?? NaN;
				zs[i] = t.goals[2 * i + 1] ?? NaN;
			}
			const boxes = [];
			for (let from = 0; from < n; from += BLOCK) {
				const b = [Infinity, Infinity, -Infinity, -Infinity];
				for (let i = from; i <= Math.min(n - 1, from + BLOCK); i++) {
					if (!Number.isNaN(xs[i])) {
						b[0] = Math.min(b[0], xs[i]);
						b[1] = Math.min(b[1], zs[i]);
						b[2] = Math.max(b[2], xs[i]);
						b[3] = Math.max(b[3], zs[i]);
					}
				}
				boxes.push(b);
			}
			// `first`: l'indice del primo goal mandato; `current`: quello corrente, che avanza
			return {id: t.id, kind: t.kind, label: t.label, color: t.color, first: t.index, current: t.index, xs, zs, boxes};
		})};
	}

	/** Aggiorna le righe senza rifarle, come l'elenco dei giocatori. */
	function renderQueues() {
		renderCommands();
		const p = players.get(selected);
		$('queues').hidden = !p;
		if (!p) {
			$('queue-list').replaceChildren();
			return;
		}
		set($('queues-title'), page('queues.title', p.name));
		const list = queues?.list.filter(q => q.tasks.length > 0) ?? [];
		set($('queues-note'), p.hidden ? page('queues.hidden') : !p.queues ? page('queues.unknown')
			: !queues ? page('loading') : list.length === 0 ? page('queues.none') : '');
		const box = $('queue-list');
		const sections = new Map([...box.children].map(s => [s.dataset.dim, s]));
		arrange(box, list.map(q => {
			let s = sections.get(q.dim);
			if (!s) {
				s = document.createElement('section');
				s.dataset.dim = q.dim;
				s.append(document.createElement('h3'), clearButton(q.dim), document.createElement('ol'));
			}
			set(s.firstElementChild, dimName(q.dim));
			able(s.children[1], !blocked(q.dim));
			fillQueue(s.lastElementChild, q, p.dim === q.dim);
			return s;
		}));
		set($('queues-more'), queues?.omitted ? page('queues.more', group(queues.omitted)) : '');
	}

	function fillQueue(ol, q, here) {
		const focused = ol.contains(document.activeElement) ? document.activeElement : null;
		const focusedAt = focused ? [...ol.children].findIndex(li => li.contains(focused)) : 0;
		const rows = new Map([...ol.children].map(li => [li.dataset.id, li]));
		arrange(ol, q.tasks.map((t, i) => {
			const li = rows.get(t.id) ?? taskRow(q.dim, t.id);
			const b = li.firstElementChild;
			if (here && i === 0) { // quella in corso, o che parte alla ripresa
				b.setAttribute('aria-current', 'true');
			} else {
				b.removeAttribute('aria-current');
			}
			b.firstElementChild.style.background = t.color;
			set(b.querySelector('.name'), taskName(t));
			const left = t.first + t.xs.length - t.current;
			set(b.querySelector('.detail'), t.kind === 'trail_follow' ? '' : goalCount(left));
			fillRowTools(li, q, i);
			return li;
		}));
		if (focused && document.activeElement !== focused) { // la riga è stata tolta
			ol.children[Math.min(focusedAt, ol.children.length - 1)]?.firstElementChild?.focus({preventScroll: true});
		}
	}

	function taskRow(dim, id) {
		const li = document.createElement('li');
		li.dataset.id = id;
		const b = document.createElement('button');
		b.type = 'button';
		b.className = 'task';
		b.title = page('queues.show');
		b.append(span('swatch'), span('name'), span('detail'));
		b.addEventListener('click', () => {
			openRow = openRow === id ? null : id;
			renderQueues();
			const t = queues?.list.find(q => q.dim === dim)?.tasks.find(e => e.id === id);
			const i = t ? t.xs.findIndex((x, n) => n >= t.current - t.first && !Number.isNaN(x)) : -1;
			if (i < 0) {
				return; // finita adesso, o tutta in un'area nascosta
			}
			stopFollowing();
			if (!scaleOf(dim) && viewOf(dim)) {
				setView(viewOf(dim));
			}
			const scale = scaleOf(dim);
			if (scale) {
				view.x = (t.xs[i] + 0.5) * scale;
				view.z = (t.zs[i] + 0.5) * scale;
				redraw();
			}
		});
		li.append(b);
		addRowTools(li, dim, id);
		return li;
	}

	const DOT_CELL = 12; // pixel CSS: al più un punto ogni quadretto, così da lontano non diventano una macchia
	const BLACK = '#1d1d21'; // l'ultimo colore di NavLayer.PALETTE
	const MIN_STEP = 1.5; // pixel veri: sotto, due goal vicini sono lo stesso punto della linea
	const STRAIGHT = 0.3; // pixel veri di scarto per cui più goal in fila sono un tratto solo: le scansioni ne hanno migliaia

	/**
	 * Le code del giocatore scelto nella vista: una linea per azione, che si interrompe ai goal nascosti, e i goal. Come
	 * nel gioco (NavLayer) i goal stanno sopra tutte le linee, le prime azioni sopra le altre, e il goal corrente della
	 * testa di ogni coda è più grande, col bordo bianco.
	 */
	function drawQueues(w, h, s, dpr) {
		if (!queues) {
			return;
		}
		const cell = DOT_CELL * dpr;
		const columns = Math.ceil(w / cell) + 4; // due quadretti oltre ogni bordo contengono il margine `m`
		const taken = new Uint8Array(columns * (Math.ceil(h / cell) + 4));
		const m = 16 * dpr;
		const drawn = []; // {color, line, dots, big} per azione
		for (const q of queues.list) {
			const scale = scaleOf(q.dim);
			if (!scale) {
				continue;
			}
			const k = scale * s;
			const ox = w / 2 - view.x * s + 0.5 * k; // il centro del blocco
			const oz = h / 2 - view.z * s + 0.5 * k;
			const inX = x => x >= -m && x <= w + m;
			const inZ = z => z >= -m && z <= h + m;
			let lastX = NaN; // l'ultimo goal dell'azione prima
			let lastZ = NaN;
			for (const t of q.tasks) {
				const line = new Path2D();
				const dots = new Path2D();
				const big = new Path2D(); // il goal corrente della testa
				const from = Math.min(t.current - t.first, t.xs.length - 1);
				let px = lastX; // l'ultimo punto della linea
				let pz = lastZ;
				let open = false; // la linea arriva a (px, pz), che si scrive solo quando cambia direzione
				let ax = 0; // da dove parte il tratto dritto in corso, e la sua direzione
				let az = 0;
				let ux = 0;
				let uz = 0;
				const turn = (x, z) => { // un tratto nuovo da (px, pz) verso (x, z)
					const d = Math.hypot(x - px, z - pz) || 1;
					ax = px;
					az = pz;
					ux = (x - px) / d;
					uz = (z - pz) / d;
				};
				const close = () => {
					if (open) {
						line.lineTo(px, pz);
						open = false;
					}
				};
				const join = (x, z) => {
					if (!Number.isNaN(px)) {
						if (inX(px) && inZ(pz) && inX(x) && inZ(z)) {
							if (!open) {
								line.moveTo(px, pz);
								turn(x, z);
								open = true;
							} else if (Math.abs((x - ax) * uz - (z - az) * ux) > STRAIGHT || (x - px) * ux + (z - pz) * uz < 0) {
								line.lineTo(px, pz);
								turn(x, z);
							}
						} else {
							close();
							const part = clip(px + m, pz + m, x + m, z + m, w + 2 * m, h + 2 * m);
							if (part) {
								line.moveTo(part[0] - m, part[1] - m);
								line.lineTo(part[2] - m, part[3] - m);
							}
						}
					}
					px = x;
					pz = z;
				};
				for (let i = from; i < t.xs.length; i++) {
					if (i > from && i % BLOCK === 0) {
						const b = t.boxes[i / BLOCK];
						const next = Math.min(i + BLOCK, t.xs.length - 1);
						if (next > i && (b[2] < b[0] || b[2] * k + ox < -m || b[0] * k + ox > w + m
								|| b[3] * k + oz < -m || b[1] * k + oz > h + m)) {
							// tutto fuori: si riparte dal suo ultimo goal, che è il primo del blocco dopo
							if (!Number.isNaN(t.xs[i])) {
								join(t.xs[i] * k + ox, t.zs[i] * k + oz);
							}
							close();
							px = t.xs[next] * k + ox;
							pz = t.zs[next] * k + oz;
							i = next - 1;
							continue;
						}
					}
					const x = t.xs[i] * k + ox;
					const z = t.zs[i] * k + oz;
					if (Number.isNaN(x)) {
						close();
						px = NaN;
						continue;
					}
					if (i === from || i === t.xs.length - 1 || !(Math.abs(x - px) < MIN_STEP && Math.abs(z - pz) < MIN_STEP)) {
						join(x, z);
					}
					if (inX(x) && inZ(z)) {
						const c = Math.floor(z / cell + 2) * columns + Math.floor(x / cell + 2);
						if (i === from && t === q.tasks[0]) {
							big.moveTo(x + 5 * dpr, z);
							big.arc(x, z, 5 * dpr, 0, 2 * Math.PI);
							taken[c] = 1;
						} else if (!taken[c]) {
							taken[c] = 1;
							dots.rect(x - 2.5 * dpr, z - 2.5 * dpr, 5 * dpr, 5 * dpr);
						}
					}
				}
				close();
				lastX = px;
				lastZ = pz;
				drawn.push({color: t.color, line, dots, big});
			}
		}
		ctx.save();
		ctx.lineJoin = 'round';
		ctx.globalAlpha = 0.65;
		ctx.lineWidth = 2 * dpr;
		for (const {color, line} of drawn) {
			ctx.strokeStyle = color;
			ctx.stroke(line);
		}
		ctx.globalAlpha = 1;
		for (const {color, dots, big} of drawn.reverse()) {
			ctx.fillStyle = color;
			ctx.lineWidth = dpr;
			ctx.strokeStyle = color === BLACK ? '#a3a3b0' : '#000000'; // l'azione nera ha il bordo grigio
			ctx.fill(dots);
			ctx.stroke(dots);
			ctx.lineWidth = 1.5 * dpr;
			ctx.strokeStyle = '#ffffff';
			ctx.fill(big);
			ctx.stroke(big);
		}
		ctx.restore();
	}

	$('toggle').addEventListener('click', () => {
		const closed = $('panel').classList.toggle('closed');
		$('toggle').setAttribute('aria-expanded', String(!closed));
	});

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
		setTheme(view.kind.id);
		renderCommands(); // alcuni strumenti valgono solo in certe viste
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
			showTitle();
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
			drawQueues(w, h, s, dpr);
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
		drawArea(w, h, s, dpr);
		drift();
		listen();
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
	let sending = false;
	let resultTimer = 0;

	/** Apre il modulo per il punto `at` (blocchi della vista), al posto di quello eventualmente aperto. */
	function openGoal(at) {
		if (!ready) {
			return;
		}
		goalKind = view.kind;
		goalForm++;
		closeMenu();
		$('goal-x').value = Math.floor(at.x);
		$('goal-z').value = Math.floor(at.z);
		$('goal-space').textContent = goalKind.shows.length > 1 ? page('send.overlay') : dimName(goalKind.space);
		if (!sending) {
			say('');
		}
		$('goal-form').hidden = false;
		renderGoal();
		$('goal-form').focus(); // non un campo (sul telefono apre la tastiera) né il bottone (Invio tenuto giù lo premerebbe)
		redraw();
	}

	function closeGoal() {
		if (goalKind) {
			goalKind = null;
			$('goal-form').hidden = true;
			canvas.focus();
			redraw();
		}
	}

	/** Riallinea il modulo aperto al giocatore scelto, senza toccare quello che è già stato scritto. */
	function renderGoal() {
		if (!goalKind) {
			return;
		}
		set($('goal-for'), page('send.for', players.get(selected)?.name ?? ''));
		$('goal-follower').hidden = !stopsFollowing(queueDim(goalKind, players.get(selected)), 'end');
		$('goal-add').disabled = sending;
	}

	/** L'esito, annunciato anche dagli screen reader; a modulo chiuso sparisce da solo. */
	function say(message, error = false) {
		clearTimeout(resultTimer);
		const r = $('goal-result');
		r.textContent = message;
		r.classList.toggle('error', error);
		if (message) {
			resultTimer = setTimeout(() => goalKind || say(''), RESULT_TIME);
		}
	}

	$('goal-form').addEventListener('submit', async e => {
		e.preventDefault();
		if (sending) {
			return;
		}
		const body = {
			action: 'goto',
			space: spaceOf(goalKind),
			x: $('goal-x').valueAsNumber,
			z: $('goal-z').valueAsNumber,
			at: 'end', // come il menu del gioco: non guarda il punto d'inserimento
		};
		const mine = epoch;
		const form = goalForm;
		const pressed = document.activeElement === $('goal-add'); // spegnendolo perde il fuoco
		sending = true;
		renderGoal();
		const answer = await command(body);
		if (mine !== epoch) {
			return;
		}
		sending = false;
		if (answer?.result === 'added' && form === goalForm) {
			closeGoal();
		}
		renderGoal();
		if (pressed && goalKind && document.activeElement === document.body) {
			$('goal-add').focus();
		}
	});

	$('goal-cancel').addEventListener('click', () => {
		closeGoal();
		if (!sending) {
			say('');
		}
	});
	document.addEventListener('keydown', e => { // un livello per volta
		if (e.key !== 'Escape' || !(drag || menu || goalKind || tool)) {
			return;
		}
		e.preventDefault();
		if (drag) {
			endDrag();
		} else if (menu) {
			closeMenu();
			canvas.focus();
		} else if (goalKind) {
			$('goal-cancel').click();
		} else if (areaTool()) {
			cancelArea();
		} else {
			selectTool(null);
		}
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

	// ---------------------------------------------------------------- comandi (WP-150)

	const BUSY = 5000; // ms per cui un comando blocca al massimo quello su cui agisce, come GoalTarget.Other
	const END_PLACE = {at: 'end'};

	/** Gli strumenti: `name` è la chiave del testo, `point` = si usano con un click o un tocco. */
	const TOOLS = [
		{id: 'goto', name: 'action.nav_goto', point: true},
		{id: 'finish', name: 'action.nav_finish', point: true},
		{id: 'spiral', name: 'goals.tool.spiral', point: true},
		{id: 'follow', name: 'action.nav_follow', point: true},
	];
	let tool = null; // quello scelto, che resta scelto dopo ogni uso; quelli d'area li aggiunge la loro sezione

	/** Dove entrano le azioni degli strumenti: `end`, `start`, o `after` la riga `id` della coda `dim`. */
	let place = END_PLACE;
	let openRow = null; // la riga con i suoi bottoni aperti
	let commandsFor = null; // il giocatore per cui valgono `place` e `openRow`
	let menu = null; // il goal del menu aperto: {dim, task, index, x, z}
	let drag = null; // la riga trascinata: {dim, li, id, from, y, moved, to}

	const spaceOf = kind => kind.shows.length > 1 ? 'overlay' : kind.space;
	const tasksOf = dim => queues?.list.find(q => q.dim === dim)?.tasks ?? [];

	/** La coda in cui finisce un punto scelto nella vista `kind`, null se non si sa o non c'è. */
	function queueDim(kind, p) {
		return kind.shows.length === 1 ? kind.space : p?.dim === OVERWORLD || p?.dim === NETHER ? p.dim : null;
	}

	/** La coda dello strumento scelto: le scansioni dall'overlay vanno sempre in quella dell'Overworld, come nel gioco. */
	const toolDim = () => tool.scan ? view.kind.space : queueDim(view.kind, players.get(selected));

	/** Un'azione nel punto `at` della coda `dim` interrompe *Segui la trail*, che resta solo se è l'ultima? */
	function stopsFollowing(dim, at) {
		const p = players.get(selected);
		if (!p) {
			return false;
		}
		if (p.hidden || !queues) {
			return (p.hidden || dim === p.dim) && p.activity?.kind === 'trail_follow';
		}
		const tasks = tasksOf(dim);
		const i = tasks.findIndex(t => t.kind === 'trail_follow');
		return i >= 0 && (at === 'end' || at !== 'start' && tasks.findIndex(t => t.id === at) >= i);
	}

	/** Il campo `at` di un'azione per la coda `dim`: una riga vale solo per la sua. */
	function placeIn(dim) {
		return place.at !== 'after' ? place.at : place.dim === dim ? place.id : 'end';
	}

	// ---- invio

	let adding = Promise.resolve();

	/**
	 * Manda un comando al giocatore scelto e ne mostra l'esito; dà la risposta, o null se non è arrivata. Le azioni nuove
	 * (quelle con una vista) partono una alla volta: su due connessioni potrebbero arrivare nell'ordine sbagliato.
	 */
	async function command(body) {
		const player = selected;
		const mine = epoch;
		const send = () => mine === epoch ? sendCommand(player, body) : null;
		if (!body.space) {
			return send();
		}
		adding = adding.then(send);
		return adding;
	}

	async function sendCommand(player, body) {
		const mine = epoch;
		const name = players.get(player)?.name ?? selectedName;
		const done = doneText(body); // adesso: dopo, l'azione può non esserci più
		say(page('send.wait'));
		let answer = null;
		let message;
		try {
			const r = await fetch('/api/command', {
				method: 'POST',
				headers: {'Content-Type': 'application/json'},
				body: JSON.stringify({player, ...body}),
			});
			if (mine === epoch && r.status === 401) {
				leave();
			}
			answer = r.ok ? await r.json() : null;
			message = answer ? resultText(name, done, answer) : r.status === 503 ? page('error.network')
				: text(r.status === 429 ? 'goals.remote.too_many' : 'goals.remote.refused', name);
		} catch {
			message = text('goals.remote.timeout', name); // caduta la connessione: non si sa se è arrivato
		}
		if (mine !== epoch) {
			return null;
		}
		const ok = accepted(answer);
		say(message, !ok);
		if (ok && !pollBusy) { // le code nuove prima del prossimo secondo
			clearTimeout(pollTimer);
			pollTimer = setTimeout(poll, 300);
		}
		return answer;
	}

	const accepted = answer => ['added', 'done', 'planning'].includes(answer?.result);

	/** La conferma di una modifica, senza nome né conti; vuota se l'esito sono solo i conti (*Cancella i goal*). */
	function doneText({action, task, dim, x, z}) {
		const label = () => {
			const t = queues?.list.flatMap(q => q.tasks).find(e => e.id === task);
			return t ? taskName(t) : page('kind.other');
		};
		switch (action) {
			case 'remove_goal': return text('nav.skipped', group(x), group(z));
			case 'cancel': return text('nav.cancelled', label());
			case 'move': return text('goals.moved', label());
			case 'clear': return text('nav.cleared', dimName(dim));
			case 'pause': return text('nav.paused');
			case 'resume': return page('goals.resumed');
			default: return '';
		}
	}

	/** Di un giocatore nascosto la risposta ha solo `result`. */
	function resultText(name, done, a) {
		const parts = [];
		if (a.result === 'added') {
			parts.push(page('result.added', name));
		} else if (a.result === 'done') {
			if (!done && a.goals === undefined) {
				return page('goals.area.done', name); // entrato intanto in un'area nascosta
			}
			parts.push(name);
			if (done) {
				parts.push(done);
			}
			if (a.goals > (done ? 1 : 0) || a.tasks > 1) {
				parts.push(text('goals.deleted', group(a.goals), group(a.tasks)));
			} else if (!done) {
				parts.push(text('goals.deleted.none'));
			}
		} else {
			const key = 'goals.remote.' + a.result;
			return text(strings['teoe_map.' + key] ? key : 'goals.remote.refused', name);
		}
		if (a.position) {
			parts.push(page('result.queue', a.position, dimName(a.queue)));
		}
		if (a.when) {
			parts.push(a.when === 'now' ? (a.position > 1 ? page('result.after') : page('result.now'))
				: a.when === 'on_enter' ? page('result.enter') : page('result.paused'));
		}
		if (a.followerStopped) {
			parts.push(page('result.follower'));
		}
		return parts.join(' · ');
	}

	// ---- modifiche in corso: le regole di GoalTarget.Other

	/** Giocatore e id di azione o di goal, dimensione (tutta la coda) o `pause` → {until, state, confirmed}. */
	const pending = new Map();

	/** Un comando su `key` è ancora in corso: finisce con un rifiuto, quando dopo la conferma cambia `state` o dopo 5 s. */
	function blocked(key) {
		const id = selected + ' ' + key;
		const p = pending.get(id);
		if (p && (performance.now() >= p.until || p.confirmed !== undefined && p.confirmed !== p.state())) {
			pending.delete(id);
		}
		return pending.has(id);
	}

	const busy = (dim, task) => blocked(task) || blocked(dim);

	/** Quello che cambia quando arriva la coda aggiornata: la versione, o l'azione in testa col suo goal corrente. */
	const queueState = dim => () => `${queues?.version} ${players.get(selected)?.queues?.heads[dim]}`;

	async function edit(key, state, body) {
		const id = selected + ' ' + key;
		const p = {until: performance.now() + BUSY, state, confirmed: undefined};
		pending.set(id, p);
		const mine = epoch;
		renderQueues();
		setTimeout(() => mine === epoch && renderQueues(), BUSY + 50);
		const answer = await command(body);
		if (mine !== epoch) {
			return;
		}
		if (answer?.result === 'done') {
			p.confirmed = state();
		} else if (pending.get(id) === p) {
			pending.delete(id);
		}
		renderQueues();
	}

	function cancelTask(dim, task) {
		if (!busy(dim, task)) {
			edit(task, queueState(dim), {action: 'cancel', task});
		}
	}

	const goalKey = ({task, index}) => task + '/' + index;

	function removeGoal(goal) {
		const {dim, task, index, x, z} = goal;
		if (!busy(dim, task) && !blocked(goalKey(goal))) {
			edit(goalKey(goal), queueState(dim), {action: 'remove_goal', task, index, x, z});
		}
	}

	/** Sposta un'azione al posto `to`, contato senza di lei. Il posto si dice con le vicine: intanto la coda può avanzare. */
	function moveTask(dim, task, to) {
		const tasks = tasksOf(dim).map(t => t.id);
		const from = tasks.indexOf(task);
		const rest = tasks.filter(id => id !== task);
		if (from < 0 || to < 0 || to > rest.length || to === from || busy(dim, task)) {
			return;
		}
		edit(task, queueState(dim), {action: 'move', task, prev: rest[to - 1] ?? null, next: rest[to] ?? null});
	}

	/** Di un giocatore nascosto si conosce solo lo stato dell'attività. */
	function isRunning() {
		const p = players.get(selected);
		return p?.queues ? p.queues.running : ['running', 'waiting'].includes(p?.activity?.state);
	}

	$('pause').addEventListener('click', () => {
		if (!blocked('pause')) {
			edit('pause', () => String(isRunning()), {action: isRunning() ? 'pause' : 'resume'});
		}
	});

	// ---- strumenti

	/** Sceglie lo strumento `id`; null = nessuno. */
	function selectTool(id) {
		tool = TOOLS.find(t => t.id === id) ?? null;
		if (tool) {
			closeMenu();
		}
		renderCommands();
	}

	/** Perché lo strumento non si può usare adesso, null se si può. */
	function toolBlocked(t) {
		const p = players.get(selected);
		return !p ? page('loading') : !p.queues ? page(p.hidden ? 'queues.hidden' : 'queues.unknown')
			: t.overlay && view.kind.shows.length < 2 ? text('goals.unavailable.overlay_only') : null;
	}

	/** Il bottone di uno strumento. Spento si può premere lo stesso, e dice perché: sul telefono non c'è il tooltip. */
	function toolButton(t) {
		const b = button('', e => {
			const why = toolBlocked(t);
			if (why) {
				say(why, true);
				return;
			}
			if ($('goal-result').classList.contains('error')) {
				say(''); // il motivo di uno strumento spento non vale per questo
			}
			selectTool(tool === t ? null : t.id);
			if (areaTool() && e.detail === 0) {
				canvas.focus(); // scelto da tastiera: gli angoli si scelgono sulla mappa
			}
		});
		b.dataset.tool = t.id;
		return b;
	}

	/** Riallinea strumenti, punto d'inserimento, menu e bottone di pausa al giocatore scelto e alle sue code. */
	function renderCommands() {
		const p = players.get(selected);
		if (commandsFor !== selected) {
			commandsFor = selected;
			place = END_PLACE;
			openRow = null;
			closeMenu();
			endDrag();
		}
		const ready = Boolean(p?.queues); // di un giocatore nascosto non ci sono
		if (!ready) {
			closeMenu();
		}
		if (tool && toolBlocked(tool)) {
			tool = null;
		}
		keepPlace();
		if (menu) {
			const t = tasksOf(menu.dim).find(e => e.id === menu.task);
			if (!t || t.current > menu.index || t.xs[menu.index - t.first] !== menu.x || t.zs[menu.index - t.first] !== menu.z) {
				closeMenu(); // raggiunto o tolto
			} else {
				able($('menu-cancel'), !busy(menu.dim, menu.task));
				able($('menu-skip'), !busy(menu.dim, menu.task) && !blocked(goalKey(menu)));
			}
		}
		if (!$('tools').children.length) {
			$('tools').append(...TOOLS.map(toolButton));
		}
		for (const b of $('tools').children) {
			const t = TOOLS.find(e => e.id === b.dataset.tool);
			const why = toolBlocked(t);
			set(b, text(t.name));
			b.setAttribute('aria-pressed', String(tool === t));
			able(b, !why);
			b.title = why ?? t.tip?.() ?? '';
		}
		canvas.classList.toggle('placing', tool !== null);
		$('tool-options').hidden = !tool;
		if (tool) {
			renderToolOptions(p);
		}
		renderArea();
		$('pause').hidden = !(ready || p?.hidden && p.activity);
		set($('pause'), text(isRunning() ? 'goals.pause' : 'goals.resume'));
		able($('pause'), !blocked('pause'));
		renderGoal();
	}

	function renderToolOptions(p) {
		const placed = tool.id !== 'follow' && tool.id !== 'delete_area'; // il primo va sempre in fondo, l'altro non aggiunge
		if (tool.point) {
			set($('tool-hint'), page('goals.hint', p.name));
		}
		$('tool-place-row').hidden = !placed;
		const select = $('tool-place');
		if (!select.options.length) {
			select.append(new Option(page('goals.place.end'), 'end'), new Option(page('goals.place.start'), 'start'));
		}
		const after = select.options[2];
		if (place.at !== 'after') {
			after?.remove();
		} else {
			const t = tasksOf(place.dim).find(e => e.id === place.id);
			if (!after) {
				select.append(new Option('', 'after'));
			}
			set(select.options[2], page('goals.place.after', t ? taskName(t) : ''));
		}
		select.value = place.at;
		$('tool-spiral').hidden = tool.id !== 'spiral';
		for (const [id, value] of [['tool-turns', defaults.turns], ['tool-gap', defaults.spiralGap]]) {
			if (!$(id).dataset.changed && $(id).value !== String(value)) {
				$(id).value = value;
			}
		}
		$('tool-finish').hidden = tool.id !== 'finish';
		set($('tool-finish'), page('goals.finish', p.name));
		$('tool-follower').hidden = !placed || !stopsFollowing(toolDim(), placeIn(toolDim()));
	}

	/** Se la riga scelta non c'è più vale quella prima; se non ne resta nessuna, l'inizio (GoalListPanel.survivor). */
	function keepPlace() {
		if (place.at !== 'after' || !queues) {
			return;
		}
		const ids = tasksOf(place.dim).map(t => t.id);
		const there = new Set(ids);
		const id = there.has(place.id) ? place.id : place.before.findLast(e => there.has(e));
		place = id ? {at: 'after', dim: place.dim, id, before: ids.slice(0, ids.indexOf(id))}
			: ids.length ? {at: 'start'} : END_PLACE;
	}

	$('tool-place').addEventListener('change', () => {
		if ($('tool-place').value !== 'after') {
			place = {at: $('tool-place').value};
			renderQueues();
		}
	});
	for (const id of ['tool-turns', 'tool-gap']) {
		$(id).addEventListener('input', () => {
			$(id).dataset.changed = 'true';
		});
	}

	/** Usa lo strumento a punto scelto in `at` (blocchi della vista). */
	function useTool(at) {
		const body = {action: tool.id, space: spaceOf(view.kind), x: Math.floor(at.x), z: Math.floor(at.z)};
		if (tool.id === 'spiral') {
			if (!$('tool-turns').checkValidity() || !$('tool-gap').checkValidity()) {
				say(text('nav.spiral.invalid'), true);
				return;
			}
			body.turns = $('tool-turns').valueAsNumber;
			body.gap = $('tool-gap').valueAsNumber;
		}
		if (tool.id === 'follow') {
			command(body);
			return;
		}
		insert(body);
	}

	/** Manda un'azione nuova nel punto d'inserimento, che poi torna in fondo. */
	async function insert(body) {
		const player = selected;
		const used = place;
		body.at = placeIn(toolDim());
		place = END_PLACE; // subito: un secondo click non aspetta l'esito del primo
		renderQueues();
		const answer = await command(body);
		if (answer && !accepted(answer) && answer.result !== 'timeout' && place === END_PLACE && player === selected) {
			place = used; // rifiutata: il punto non è stato usato
			renderQueues();
		}
		return answer;
	}

	/** Un click o un tocco fermo sulla mappa. */
	function tapped(e) {
		if (tool) {
			if (tool.point) {
				useTool(blockAt(e.clientX, e.clientY));
			} else {
				areaTap(chunkAt(e.clientX, e.clientY));
			}
			return;
		}
		const goal = goalAt(e.clientX, e.clientY, e.pointerType === 'mouse' ? 10 : 22);
		if (goal) {
			openMenu(goal, e.clientX, e.clientY);
		}
	}

	// ---- menu di un goal

	/** Il goal disegnato più vicino a un pixel della pagina, entro `reach` pixel. */
	function goalAt(cx, cy, reach) {
		const at = blockAt(cx, cy);
		let best = reach / view.scale;
		let found = null;
		for (const {dim, tasks} of queues?.list ?? []) {
			const scale = scaleOf(dim);
			if (!scale) {
				continue;
			}
			for (const t of tasks) {
				for (let i = t.current - t.first; i < t.xs.length; i++) {
					const d = Math.hypot((t.xs[i] + 0.5) * scale - at.x, (t.zs[i] + 0.5) * scale - at.z);
					if (d < best) { // mai con NaN, un goal nascosto
						best = d;
						found = {dim, task: t.id, index: t.first + i, x: t.xs[i], z: t.zs[i], name: taskName(t)};
					}
				}
			}
		}
		return found;
	}

	function openMenu(goal, cx, cy) {
		menu = goal;
		set($('menu-title'), `${goal.name} · ${coords(goal.x, goal.z)}`);
		set($('menu-skip'), text('action.nav_skip'));
		set($('menu-cancel'), text('action.nav_cancel_task'));
		const box = $('menu');
		box.hidden = false;
		box.style.left = Math.max(8, Math.min(cx, window.innerWidth - box.offsetWidth - 8)) + 'px';
		box.style.top = Math.max(8, Math.min(cy, window.innerHeight - box.offsetHeight - 8)) + 'px';
		renderCommands();
		$('menu-skip').focus();
	}

	function closeMenu() {
		menu = null;
		$('menu').hidden = true;
	}

	for (const [id, action] of [['menu-skip', removeGoal], ['menu-cancel', goal => cancelTask(goal.dim, goal.task)]]) {
		$(id).addEventListener('click', () => {
			if ($(id).getAttribute('aria-disabled') !== 'true') {
				const goal = menu;
				closeMenu();
				canvas.focus();
				action(goal);
			}
		});
	}
	$('menu').addEventListener('keydown', e => {
		if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
			e.preventDefault();
			$(document.activeElement === $('menu-skip') ? 'menu-cancel' : 'menu-skip').focus();
		}
	});
	document.addEventListener('pointerdown', e => {
		if (menu && !$('menu').contains(e.target)) {
			closeMenu();
		}
	});

	// ---- righe dell'elenco

	function button(label, click, cls = '') {
		const b = document.createElement('button');
		b.type = 'button';
		b.className = cls;
		b.textContent = label;
		b.addEventListener('click', click);
		return b;
	}

	/** Spegne un bottone lasciandogli il fuoco: `disabled` lo farebbe perdere a chi usa la tastiera. */
	function able(b, on) {
		b.setAttribute('aria-disabled', String(!on));
	}

	function clearButton(dim) {
		return button(text('action.nav_clear'), () => {
			if (!blocked(dim)) {
				edit(dim, queueState(dim), {action: 'clear', dim});
			}
		}, 'clear');
	}

	function addRowTools(li, dim, id) {
		const position = () => tasksOf(dim).findIndex(t => t.id === id);
		const cancel = button('×', () => cancelTask(dim, id), 'cancel');
		cancel.title = text('action.nav_cancel_task');
		cancel.setAttribute('aria-label', cancel.title);
		const handle = span('handle');
		handle.title = page('goals.drag');
		handle.textContent = '⠿';
		const tools = document.createElement('div');
		tools.className = 'row-tools';
		const up = button('▲', () => moveTask(dim, id, position() - 1), 'up');
		up.title = page('goals.up');
		up.setAttribute('aria-label', up.title);
		const down = button('▼', () => moveTask(dim, id, position() + 1), 'down');
		down.title = page('goals.down');
		down.setAttribute('aria-label', down.title);
		tools.append(button(page('goals.after'), () => {
			place = place.id === id ? END_PLACE : {at: 'after', dim, id, before: []};
			renderQueues();
		}, 'after'), up, down);
		li.append(cancel, handle, tools);
		li.addEventListener('keydown', e => {
			if (e.key === 'Delete') {
				e.preventDefault();
				cancelTask(dim, id);
			}
		});

		handle.addEventListener('pointerdown', e => {
			if (e.button !== 0 || drag || busy(dim, id)) {
				return;
			}
			e.preventDefault();
			handle.setPointerCapture(e.pointerId);
			drag = {dim, li, id, from: e.clientY, y: e.clientY, moved: false, to: null};
			li.classList.add('dragged');
			requestAnimationFrame(scrollDrag);
		});
		handle.addEventListener('pointermove', e => {
			if (drag?.li === li) {
				drag.moved ||= Math.abs(e.clientY - drag.y) > 3;
				if (drag.moved) {
					drag.y = e.clientY;
					markDrop();
				}
			}
		});
		handle.addEventListener('pointerup', () => {
			if (drag?.li === li) {
				if (drag.moved) {
					markDrop(); // intanto le righe possono essere cambiate
				}
				const to = drag.to;
				endDrag();
				if (to !== null) {
					moveTask(dim, id, to);
				}
			}
		});
		handle.addEventListener('lostpointercapture', () => drag?.li === li && endDrag());
	}

	function fillRowTools(li, q, i) {
		const {id} = q.tasks[i];
		const off = busy(q.dim, id);
		li.classList.toggle('busy', off);
		li.classList.toggle('open', openRow === id);
		li.classList.toggle('insert', place.id === id);
		li.firstElementChild.setAttribute('aria-expanded', String(openRow === id));
		li.querySelector('.after').setAttribute('aria-pressed', String(place.id === id));
		able(li.querySelector('.cancel'), !off);
		able(li.querySelector('.up'), !off && i > 0);
		able(li.querySelector('.down'), !off && i < q.tasks.length - 1);
	}

	/** Segna dove cadrebbe la riga trascinata: `to` è il posto contato senza di lei. */
	function markDrop() {
		const ol = drag.li.parentElement;
		if (!ol) {
			endDrag(); // finita o tolta intanto
			return;
		}
		const rest = [...ol.children].filter(li => li !== drag.li);
		drag.to = rest.filter(li => {
			const r = li.getBoundingClientRect();
			return r.top + r.height / 2 < drag.y;
		}).length;
		rest.forEach((li, i) => {
			li.classList.toggle('drop-before', i === drag.to);
			li.classList.toggle('drop-after', i === rest.length - 1 && drag.to === rest.length);
		});
	}

	/** Vicino a un bordo dell'elenco lo scorre, ma solo dalla parte verso cui si trascina: una riga può partire da lì. */
	function scrollDrag() {
		if (!drag) {
			return;
		}
		const r = $('panel').getBoundingClientRect();
		const step = !drag.moved ? 0 : drag.y < Math.min(drag.from, r.top + 40) ? -8
			: drag.y > Math.max(drag.from, r.bottom - 40) ? 8 : 0;
		if (step) {
			$('panel').scrollTop += step;
			markDrop();
		}
		requestAnimationFrame(scrollDrag);
	}

	function endDrag() {
		if (drag) {
			drag.li.classList.remove('dragged');
			for (const li of document.querySelectorAll('.drop-before, .drop-after')) {
				li.classList.remove('drop-before', 'drop-after');
			}
			drag = null;
		}
	}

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
		pointers.forEach(p => p.tap = false); // il rilascio non è più un tocco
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
		closeMenu();
		if (e.pointerType !== 'mouse' && pointers.size === 0) {
			press = {id: e.pointerId, x: e.clientX, y: e.clientY, timer: setTimeout(finishPress, LONG_PRESS)};
		}
		canvas.setPointerCapture(e.pointerId);
		pointers.forEach(p => p.tap = false);
		pointers.set(e.pointerId, {x: e.clientX, y: e.clientY, moved: false,
			tap: pointers.size === 0 && (e.pointerType !== 'mouse' || e.button === 0)});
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
		if (!p.moved) { // p è ancora dove si è premuto: superata la soglia la mappa recupera anche quei pixel
			if (pointers.size === 1 && Math.hypot(e.clientX - p.x, e.clientY - p.y) < PRESS_SLOP) {
				return;
			}
			p.moved = true;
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
	canvas.addEventListener('pointerup', e => {
		const p = pointers.get(e.pointerId);
		release(e);
		if (p?.tap && !p.moved) {
			tapped(e);
		}
	});
	canvas.addEventListener('pointercancel', release);
	canvas.addEventListener('pointerleave', () => {
		$('coords').textContent = '';
	});

	// ---------------------------------------------------------------- strumenti d'area (WP-151)

	const MAX_CHUNK = 30_000_000 / 16; // come GoalMessage
	const SENT_TIME = 1500; // ms per cui l'area mandata resta sulla mappa dopo la risposta
	const KEY_STEP = 60; // pixel per ogni freccia; con Maiusc quattro volte

	/** Gli strumenti: `scan` = con la distanza tra le righe; `overlay` = solo da quella vista, come nel gioco. */
	const AREA_TOOLS = [
		{id: 'scan_area', scan: true, name: 'action.nav_scan_area', tip: () => page('goals.area.scan')},
		{id: 'scan_trails', scan: true, overlay: true, name: 'action.nav_scan_nether_trails',
			tip: () => page('goals.area.trails')},
		{id: 'delete_area', scan: false, name: 'goals.tool.delete', tip: () => page('goals.area.delete')},
	];
	TOOLS.push(...AREA_TOOLS);

	let corner = null; // il primo angolo, in chunk della vista: {x, z, kind, tool, player}
	let mouse = null; // il puntatore del mouse sulla mappa, in pixel; null = dita o tastiera, conta il centro
	let sent = null; // l'area appena mandata: {a, b, kind, tool}
	let areaBusy = false;
	let gapTouched = false; // la distanza l'ha scritta chi guarda: non segue più la config
	let late = []; // gli esiti definitivi ancora sullo schermo: {id, text, error, until}

	/** Lo strumento scelto, se è d'area. */
	const areaTool = () => AREA_TOOLS.includes(tool) ? tool : null;

	/**
	 * Il primo angolo, se vale ancora: con un'altra vista le coordinate sono altre, e con un altro giocatore (quello di prima
	 * può essere uscito) il secondo tocco agirebbe sulle code sbagliate.
	 */
	function firstCorner() {
		if (corner && (corner.tool !== areaTool() || corner.kind !== view.kind || corner.player !== selected)) {
			corner = null;
		}
		return corner;
	}

	/** A ogni stato: distanza di partenza ed esiti definitivi. */
	function updateArea(s) {
		if (!gapTouched) {
			$('area-gap').value = s.defaults.rowGap;
		}
		if (s.outcomes) {
			showLate(s.outcomes);
		}
	}

	/** Riallinea angolo e suggerimento a vista, giocatore e strumento: la chiama `renderCommands`. */
	function renderArea() {
		const t = areaTool();
		$('area-gap-row').hidden = !t?.scan;
		redraw();
		if (!t) {
			corner = null;
			return;
		}
		set($('tool-hint'), areaBusy ? page('send.wait') : firstCorner() ? page('goals.area.second', selectedName)
			: `${t.tip()} ${page('goals.area.first', selectedName)}`);
	}

	function resetArea() {
		selectTool(null);
		corner = null;
		sent = null;
		areaBusy = false;
		gapTouched = false;
		late = [];
	}

	/** Annulla un livello: il primo angolo, poi lo strumento. */
	function cancelArea() {
		if (firstCorner()) {
			corner = null;
			renderArea();
		} else {
			selectTool(null);
		}
	}

	/** Il chunk della vista sotto un pixel della pagina. */
	function chunkAt(cx, cy) {
		const at = blockAt(cx, cy);
		const chunk = v => Math.max(-MAX_CHUNK, Math.min(MAX_CHUNK, Math.floor(v / 16)));
		return {x: chunk(at.x), z: chunk(at.z)};
	}

	/** Il chunk sotto il mouse, o quello al centro della mappa. */
	function aimedChunk() {
		const r = canvas.getBoundingClientRect();
		return mouse ? chunkAt(mouse.x, mouse.y) : chunkAt(r.left + r.width / 2, r.top + r.height / 2);
	}

	/** Un click, un tocco o Invio con uno strumento d'area: il primo angolo, o il secondo e il comando parte. */
	function areaTap(at) {
		const t = areaTool();
		if (!t || areaBusy) {
			return;
		}
		if (t.scan && !$('area-gap').reportValidity()) { // dice i limiti; l'angolo resta
			return;
		}
		const from = firstCorner();
		if (from) {
			corner = null;
			sendArea(t, from, at);
		} else {
			corner = {...at, kind: view.kind, tool: t, player: selected};
		}
		renderArea();
	}

	async function sendArea(t, a, b) {
		const mine = epoch;
		const body = {action: t.id, space: a.kind.shows.length > 1 ? 'overlay' : a.kind.space,
			x1: a.x, z1: a.z, x2: b.x, z2: b.z};
		if (t.scan) {
			body.gap = $('area-gap').valueAsNumber;
		}
		const shown = {a, b, kind: a.kind, tool: t};
		sent = shown;
		areaBusy = true;
		const answer = await (t.scan ? insert(body) : command(body));
		if (mine !== epoch) {
			return;
		}
		areaBusy = false;
		renderArea();
		const early = answer && late.find(l => l.id === answer.id);
		if (early) {
			say(early.text, early.error); // arrivato con lo stato prima della risposta: "in calcolo" non lo copre
		}
		setTimeout(() => {
			if (sent === shown) {
				sent = null;
				redraw();
			}
		}, SENT_TIME);
	}

	/** Gli esiti definitivi: solo le trail del Nether ne hanno uno. Più di uno insieme, uno per riga. */
	function showLate(outcomes) {
		const now = performance.now();
		late = late.filter(l => l.until > now);
		for (const o of outcomes) {
			late.push({id: o.id, text: `${text('nav.kind.trail_scan')} · ${resultText(o.name, '', o)}`, error: !accepted(o), until: now + RESULT_TIME});
		}
		say(late.map(l => l.text).join('\n'), late.some(l => l.error));
	}

	/** Il rettangolo tra i due angoli con la sua grandezza, e il centro della mappa se è lui che conta. */
	function drawArea(w, h, s, dpr) {
		const t = areaTool();
		const a = firstCorner();
		const area = a ? {a, b: aimedChunk(), tool: t} : sent?.kind === view.kind ? sent : null;
		ctx.save();
		if (area) {
			// oltre i bordi dello schermo non serve: da vicino un lato può essere di milioni di pixel
			const m = 10 * dpr;
			const px = v => Math.max(-m, Math.min(w + m, (v * 16 - view.x) * s + w / 2));
			const pz = v => Math.max(-m, Math.min(h + m, (v * 16 - view.z) * s + h / 2));
			const [x0, x1] = [px(Math.min(area.a.x, area.b.x)), px(Math.max(area.a.x, area.b.x) + 1)];
			const [z0, z1] = [pz(Math.min(area.a.z, area.b.z)), pz(Math.max(area.a.z, area.b.z) + 1)];
			const color = area.tool.scan ? '#5ad1ff' : '#ff7b72';
			ctx.globalAlpha = 0.18;
			ctx.fillStyle = color;
			ctx.fillRect(x0, z0, x1 - x0, z1 - z0);
			ctx.globalAlpha = 1;
			for (const [c, width] of [['rgba(0, 0, 0, 0.7)', 4], [color, 2]]) {
				ctx.strokeStyle = c;
				ctx.lineWidth = width * dpr;
				ctx.strokeRect(x0, z0, x1 - x0, z1 - z0);
			}
			drawAreaSize(area, area.b.x < area.a.x ? x0 : x1, area.b.z < area.a.z ? z0 : z1, w, h, dpr);
		}
		if (t && !mouse && (a || canvas.matches(':focus-visible'))) {
			ctx.beginPath();
			for (const [dx, dy] of [[1, 0], [0, 1]]) {
				ctx.moveTo(w / 2 - dx * 9 * dpr, h / 2 - dy * 9 * dpr);
				ctx.lineTo(w / 2 + dx * 9 * dpr, h / 2 + dy * 9 * dpr);
			}
			for (const [c, width] of [['#000000', 4], ['#ffffff', 1.5]]) {
				ctx.strokeStyle = c;
				ctx.lineWidth = width * dpr;
				ctx.stroke();
			}
		}
		ctx.restore();
	}

	/** La grandezza accanto al secondo angolo (x, z), fuori dal rettangolo, sempre dentro lo schermo. */
	function drawAreaSize({a, b}, x, z, w, h, dpr) {
		const [cx, cz] = [Math.abs(a.x - b.x) + 1, Math.abs(a.z - b.z) + 1];
		const label = text('select.size', group(cx), group(cz), group(cx * 16), group(cz * 16));
		ctx.font = `${13 * dpr}px system-ui, sans-serif`;
		ctx.textAlign = 'left';
		ctx.textBaseline = 'middle';
		const width = ctx.measureText(label).width;
		const gap = 14 * dpr;
		const tx = Math.max(gap, Math.min(w - width - gap, b.x < a.x ? x - width : x));
		const tz = Math.max(gap, Math.min(h - gap, b.z < a.z ? z - gap : z + gap));
		ctx.lineWidth = 4 * dpr;
		ctx.strokeStyle = 'rgba(0, 0, 0, 0.85)';
		ctx.strokeText(label, tx, tz);
		ctx.fillStyle = '#ffffff';
		ctx.fillText(label, tx, tz);
	}

	$('area-gap').addEventListener('input', () => {
		gapTouched = true;
	});

	canvas.addEventListener('pointermove', e => {
		if (e.pointerType === 'mouse') {
			mouse = {x: e.clientX, y: e.clientY};
			if (areaTool()) {
				redraw();
			}
		}
	});
	canvas.addEventListener('focus', () => {
		if (canvas.matches(':focus-visible')) {
			mouse = null; // da tastiera conta il centro, anche col mouse fermo sulla mappa
			redraw();
		}
	});
	canvas.addEventListener('pointerleave', () => {
		if (mouse) {
			mouse = null;
			redraw();
		}
	});
	canvas.addEventListener('pointerdown', e => {
		if (e.pointerType !== 'mouse') {
			mouse = null;
		}
		if (areaTool()) {
			cancelPress(); // il dito fermo non apre il modulo
		}
	});

	// In cattura, prima di chi apre il modulo del goal: con uno strumento d'area clic destro e Invio sono suoi.
	canvas.addEventListener('contextmenu', e => {
		if (areaTool()) {
			e.preventDefault();
			e.stopImmediatePropagation();
			if (pointers.size === 0) { // il tocco lungo di Android non annulla
				cancelArea();
			}
		}
	}, true);
	canvas.addEventListener('keydown', e => {
		if (areaTool() && e.key === 'Enter') {
			e.preventDefault();
			e.stopImmediatePropagation();
			if (!e.repeat) {
				areaTap(aimedChunk());
			}
		}
	}, true);
	// Con il fuoco sulla mappa le frecce la spostano, + e − cambiano lo zoom: senza, da tastiera un'area non si sceglie.
	canvas.addEventListener('keydown', e => {
		const step = {ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1]}[e.key];
		const factor = {'+': 1.25, '-': 0.8}[e.key];
		if (e.ctrlKey || e.altKey || e.metaKey || !step && !factor) {
			return;
		}
		e.preventDefault();
		mouse = null;
		if (step) {
			const pixels = KEY_STEP * (e.shiftKey ? 4 : 1);
			stopFollowing();
			view.x += step[0] * pixels / view.scale;
			view.z += step[1] * pixels / view.scale;
			redraw();
		} else {
			const r = canvas.getBoundingClientRect();
			zoom(factor, r.left + r.width / 2, r.top + r.height / 2);
		}
	});

	// ---------------------------------------------------------------- atmosfera (WP-154)

	// Lo sfondo di ogni vista sta su due canvas sotto la mappa: `#backdrop` ha il motivo, fermo finché non ci si sposta, e
	// `#ambient` quello che si muove da solo. I colori dei pannelli sono in app.css, sotto `data-theme`.
	const MOTIF = 1024; // pixel CSS dopo cui il motivo si ripete
	const FADE = 250; // ms, come le transizioni di app.css
	const FRAME = 33; // ms: quello che si muove da solo non passa i 30 disegni al secondo, e se è lento ne ha molti meno
	const FAINT = 0.5; // sotto la mappa il motivo ha metà dell'opacità che ha dietro all'accesso
	const SONAR = {period: 4000, pulse: 1300, size: 104};

	/**
	 * `paint`: i piani del motivo, dal più lontano, con `depth` = quanto seguono la mappa (la parallasse); `live`: quello
	 * che si muove da solo, ogni `every` ms.
	 */
	const THEMES = {
		overworld: {paint: () => [{depth: 0.25, image: relief(5, false, '#9ccbe6')}]},
		the_nether: {paint: () => [{depth: 0.25, image: relief(14, true, '#ff8a5c')}], live: drawEmbers, every: 80},
		overlay: {paint: () => [{depth: 0.25, image: relief(83, false, '#8fd8cc')}]},
		the_end: {paint: () => [{depth: 0.1, image: stars(5, 210, 0.7, 0.45)}, {depth: 0.25, image: stars(8, 60, 1.1, 0.75)}],
			live: drawTwinkles, every: 200},
	};

	const still = matchMedia('(prefers-reduced-motion: reduce)');
	const back = $('backdrop').getContext('2d');
	const ambient = $('ambient').getContext('2d');
	const sky = {theme: null, before: null, since: 0, x: 0, z: 0, last: null, scale: 0}; // x, z: quanto ci si è spostati, in pixel CSS
	let wakeTimer = 0;
	let wakeFrame = 0;
	let sonar = {id: null, since: 0};

	/** Numeri casuali sempre uguali per lo stesso seme: il motivo non cambia a ogni apertura. */
	function random(seed) {
		let a = seed * 0x9e3779b9 | 0;
		return () => {
			a = a + 0x6d2b79f5 | 0;
			let t = Math.imul(a ^ a >>> 15, a | 1);
			t ^= t + Math.imul(t ^ t >>> 7, t | 61);
			return ((t ^ t >>> 14) >>> 0) / 2 ** 32;
		};
	}

	/** I pixel veri per pixel CSS del motivo: su un telefono a 3x non serve tutta la memoria che chiederebbe. */
	const motifScale = () => Math.min(2, window.devicePixelRatio || 1);

	function motif(paint) {
		const k = motifScale();
		const c = document.createElement('canvas').getContext('2d');
		c.canvas.width = c.canvas.height = MOTIF * k;
		c.scale(k, k);
		paint(c);
		return c.canvas;
	}

	/** Le curve di livello di un rilievo inventato, che si ripete senza bordi; una ogni cinque è più marcata. */
	function relief(seed, ridged, color) {
		const n = 160; // quadretti per lato
		const next = random(seed);
		const heights = new Float32Array((n + 1) ** 2);
		for (const [cells, weight] of ridged ? [[3, 1.1], [6, 0.4], [12, 0.1]] : [[3, 1], [6, 0.5], [12, 0.2]]) {
			const slopes = Array.from({length: cells ** 2}, () => {
				const a = next() * 2 * Math.PI;
				return [Math.cos(a), Math.sin(a)];
			});
			const slope = (i, j, x, z) => {
				const [a, b] = slopes[j % cells * cells + i % cells];
				return a * (x - i) + b * (z - j);
			};
			const ease = t => t * t * t * (t * (t * 6 - 15) + 10);
			const mix = (a, b, t) => a + (b - a) * t;
			for (let j = 0; j <= n; j++) {
				for (let i = 0; i <= n; i++) {
					const [x, z] = [i / n * cells, j / n * cells];
					const [a, b] = [Math.floor(x), Math.floor(z)];
					const u = ease(x - a);
					const v = mix(mix(slope(a, b, x, z), slope(a + 1, b, x, z), u),
						mix(slope(a, b + 1, x, z), slope(a + 1, b + 1, x, z), u), ease(z - b));
					heights[j * (n + 1) + i] += weight * (ridged && cells < 12 ? 0.5 - Math.abs(v) * 1.5 : v); // creste, nel Nether
				}
			}
		}
		const gap = 0.085; // dislivello tra due curve
		const thin = new Path2D();
		const thick = new Path2D();
		const size = MOTIF / n;
		for (let j = 0; j < n; j++) {
			for (let i = 0; i < n; i++) {
				const at = j * (n + 1) + i;
				const h = [heights[at], heights[at + 1], heights[at + n + 2], heights[at + n + 1]]; // in senso orario
				for (let l = Math.ceil(Math.min(...h) / gap); l * gap < Math.max(...h); l++) {
					const cut = []; // dove la curva passa sui quattro lati
					for (let e = 0; e < 4; e++) {
						const [p, q] = [h[e], h[(e + 1) % 4]];
						if (p < l * gap !== q < l * gap) {
							const t = (l * gap - p) / (q - p);
							cut.push([[t, 0], [1, t], [1 - t, 1], [0, 1 - t]][e]);
						}
					}
					if (cut.length === 4 && (h[0] + h[1] + h[2] + h[3] < 4 * l * gap) !== h[0] < l * gap) {
						cut.unshift(cut.pop()); // una sella: il centro dice quali angoli sono uniti
					}
					const path = l % 5 === 0 ? thick : thin;
					for (let e = 0; e + 1 < cut.length; e += 2) {
						path.moveTo((i + cut[e][0]) * size, (j + cut[e][1]) * size);
						path.lineTo((i + cut[e + 1][0]) * size, (j + cut[e + 1][1]) * size);
					}
				}
			}
		}
		return motif(c => {
			c.strokeStyle = color;
			c.lineCap = 'round';
			for (const [path, alpha, width] of [[thin, 0.15, 1], [thick, 0.22, 1.4]]) {
				c.globalAlpha = alpha;
				c.lineWidth = width;
				c.stroke(path);
			}
		});
	}

	/** Un piano di stelle, rotonde e sfumate: una quadrata sembrerebbe un chunk visto da lontano. */
	function stars(seed, count, size, light) {
		const next = random(seed);
		return motif(c => {
			for (let i = 0; i < count; i++) {
				const r = size * (0.7 + next() * 0.8);
				glow(c, r + next() * (MOTIF - 2 * r), r + next() * (MOTIF - 2 * r), r, light * (0.3 + 0.7 * next()),
					next() < 0.3 ? '#c9a8f0' : '#dcd2f5');
			}
		});
	}

	/** Un punto di luce senza un bordo netto. */
	function glow(c, x, y, r, alpha, color) {
		c.fillStyle = color;
		for (const [size, part] of [[1, 0.55], [1.7, 0.3], [2.6, 0.15]]) {
			c.globalAlpha = alpha * part;
			c.beginPath();
			c.arc(x, y, r * size, 0, 2 * Math.PI);
			c.fill();
		}
	}

	function sizeSky() {
		const dpr = window.devicePixelRatio || 1;
		for (const [{canvas: c}, k] of [[back, dpr], [ambient, 1]]) { // braci e stelle sono sfumate: basta un pixel CSS
			c.width = Math.max(1, Math.round(c.clientWidth * k));
			c.height = Math.max(1, Math.round(c.clientHeight * k));
		}
		if (sky.scale !== motifScale()) { // finestra passata su un altro schermo
			sky.scale = motifScale();
			for (const t of Object.values(THEMES)) {
				t.planes = null;
			}
		}
		paintBackdrop();
		if (sky.theme) {
			wake(); // il ridimensionamento cancella anche `#ambient`
		}
	}

	/** Passa all'atmosfera della vista `id`: qui sfuma il motivo, in app.css i colori dei pannelli. */
	function setTheme(id) {
		if (sky.theme === id) {
			return;
		}
		document.documentElement.dataset.theme = id;
		sky.before = sky.theme;
		sky.theme = id;
		planesOf(id); // la prima volta costa qualche decina di ms: prima che la sfumatura cominci
		sky.since = performance.now();
		ambient.clearRect(0, 0, ambient.canvas.width, ambient.canvas.height);
		if (!sky.before) {
			paintBackdrop(); // la prima: non c'è nulla da cui sfumare
		}
		wake(true);
	}

	/** Quanto è avanti il passaggio all'atmosfera di adesso, 0..1. */
	const faded = () => still.matches || !sky.before ? 1 : Math.min(1, Math.max(0, (performance.now() - sky.since) / FADE));

	/** I piani del motivo di una vista, preparati al primo uso. */
	const planesOf = id => THEMES[id].planes ??= THEMES[id].paint()
		.map(({depth, image}) => ({depth, fill: back.createPattern(image, 'repeat')}));

	/** Di quanti pixel veri è spostato un piano del motivo. */
	const shiftOf = (v, depth) => -Math.round((v * depth % MOTIF) * (window.devicePixelRatio || 1));

	function paintBackdrop() {
		const {width: w, height: h} = back.canvas;
		const dpr = window.devicePixelRatio || 1;
		const strength = running ? FAINT : 1;
		back.setTransform(1, 0, 0, 1, 0, 0);
		back.clearRect(0, 0, w, h);
		const now = faded();
		for (const [id, alpha] of [[sky.before, 1 - now], [sky.theme, now]]) {
			if (!id || alpha <= 0) {
				continue;
			}
			back.globalAlpha = alpha * strength;
			for (const {depth, fill} of planesOf(id)) {
				const k = dpr / sky.scale;
				fill.setTransform(new DOMMatrix([k, 0, 0, k, shiftOf(sky.x, depth), shiftOf(sky.z, depth)]));
				back.fillStyle = fill;
				back.fillRect(0, 0, w, h);
			}
		}
		back.globalAlpha = 1;
	}

	/** A ogni disegno della mappa: il motivo la segue, più piano. Un cambio di vista non è uno spostamento. */
	function drift() {
		const last = sky.last;
		sky.last = {...view};
		if (still.matches || last?.kind !== view.kind) {
			return;
		}
		const place = () => planesOf(sky.theme).map(({depth}) => `${shiftOf(sky.x, depth)} ${shiftOf(sky.z, depth)}`).join();
		const old = place();
		sky.x += (view.x - last.x) * view.scale;
		sky.z += (view.z - last.z) * view.scale;
		if (place() !== old) { // spostato di almeno un pixel
			paintBackdrop();
		}
	}

	/** Un numero in 0..1 fisso per `i`, per posizioni e tempi di braci e stelle. */
	const scatter = i => {
		const v = Math.sin(i * 127.1 + 311.7) * 43758.5453;
		return v - Math.floor(v);
	};

	const wrap = (v, size) => (v % size + size) % size;

	/** Le braci del Nether: ognuna sale un tratto, si accende e si spegne, poi riparte da un altro punto. */
	function drawEmbers(c, w, h, now) {
		const count = Math.min(26, Math.round(w * h / 45000));
		for (let i = 0; i < count; i++) {
			const life = 9000 + 7000 * scatter(i);
			const age = now / life + scatter(i + 50);
			const turn = i + 97 * (Math.floor(age) % 1000);
			const t = age % 1;
			const x = scatter(turn + 0.3) * w + Math.sin(t * 9 + i) * 9 - sky.x * 0.4;
			const y = scatter(turn + 0.6) * (h + 120) - t * 190 - sky.z * 0.4;
			glow(c, wrap(x, w), wrap(y, h + 40) - 20, 1.6 + 1.2 * scatter(i + 9), 0.2 * Math.sin(Math.PI * t), '#ff8a5c');
		}
	}

	/** Le poche stelle dell'End che pulsano. */
	function drawTwinkles(c, w, h, now) {
		const count = Math.min(16, Math.round(w * h / 70000));
		for (let i = 0; i < count; i++) {
			const light = 0.5 + 0.5 * Math.sin(now / (900 + 900 * scatter(i)) + i * 2);
			glow(c, wrap(scatter(i + 0.2) * w - sky.x * 0.25, w), wrap(scatter(i + 0.7) * h - sky.z * 0.25, h),
				1.1 + 0.5 * scatter(i + 30), 0.08 + 0.3 * light, '#efe6ff');
		}
	}

	/** Il giocatore seguito, se è sulla mappa: `draw` lo tiene al centro, dove sta `#sonar`. */
	const followed = () => running && ready && scaleOf(players.get(follow)?.dim) ? follow : null;

	/** A ogni disegno della mappa: l'impulso parte appena si segue un giocatore e smette con lui. */
	function listen() {
		const id = followed();
		if (id !== sonar.id) {
			sonar = {id, since: performance.now()};
			$('sonar').hidden = true;
			if (id !== null) {
				wake(true);
			}
		}
	}

	/** Disegna l'impulso; dà i ms fino al prossimo disegno. */
	function pulse(now) {
		if (sonar.id === null) {
			return Infinity;
		}
		const at = Math.max(0, now - sonar.since) % SONAR.period;
		const ring = $('sonar');
		ring.hidden = at >= SONAR.pulse;
		if (ring.hidden) {
			return SONAR.period - at;
		}
		const t = at / SONAR.pulse;
		const size = 22 + (SONAR.size - 22) * (1 - (1 - t) ** 2);
		ring.style.width = ring.style.height = size + 'px';
		ring.style.opacity = 0.85 * (1 - t);
		return FRAME;
	}

	/** Fa ripartire quello che si muove da solo, se è fermo; con `soon` non aspetta il prossimo disegno già previsto. */
	function wake(soon = false) {
		if (soon) {
			clearTimeout(wakeTimer);
			wakeTimer = 0;
		}
		if (!wakeTimer && !wakeFrame) {
			wakeFrame = requestAnimationFrame(animate);
		}
	}

	/** Un disegno di quello che si muove da solo; il prossimo c'è solo se serve, e mai con la scheda nascosta. */
	function animate() {
		wakeFrame = 0;
		if (document.hidden) {
			return; // riparte da visibilitychange
		}
		const now = performance.now();
		const {live, every} = THEMES[sky.theme];
		let wait = Infinity;
		if (sky.before) {
			paintBackdrop();
			if (faded() === 1) {
				sky.before = null;
			} else {
				wait = FRAME;
			}
		}
		if (still.matches) {
			ambient.clearRect(0, 0, ambient.canvas.width, ambient.canvas.height);
			$('sonar').hidden = true;
			return;
		}
		if (live) {
			const {width: w, height: h} = ambient.canvas;
			ambient.clearRect(0, 0, w, h);
			live(ambient, w, h, now);
			wait = Math.min(wait, every);
		}
		wait = Math.min(wait, pulse(now));
		if (wait < Infinity) {
			wakeTimer = setTimeout(() => {
				wakeTimer = 0;
				wake();
			}, wait - 8); // il disegno arriva col prossimo fotogramma dello schermo
		}
	}

	/** Il nome della vista, un istante sopra la mappa. */
	function showTitle() {
		const e = $('title');
		e.textContent = text('view.' + view.kind.id);
		e.classList.remove('shown');
		void e.offsetWidth; // così l'animazione riparte anche se era a metà
		e.classList.add('shown');
	}

	still.addEventListener('change', () => {
		paintBackdrop();
		wake(true);
	});
	window.addEventListener('resize', sizeSky);

	sizeSky();
	setTheme(view.kind.id);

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
