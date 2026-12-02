(() => {
    'use strict';

    const state = {
        loading: true,
        needsSetup: false,
        user: null,
        csrfToken: '',
        syncMeta: null,
        activeTab: 'izdaja', // izdaja | inventura | zaloga | premiki | uporabniki
        warehouses: [],
        items: [],
        logs: [],
        adminUsers: [],
        adminTokens: [],

        // Izdaja
        dispatchQuery: '',
        dispatchCart: [], // { uid, sku, name, boxTotal, completeSets, mode, stockId, boxNum, shelf, maxQty, qty, locations }
        dispatchReceiptNo: '',
        dispatchNote: '',
        lastDispatchReceipt: null,

        // Inventura
        auditWhFilter: 'all',
        auditShelfFilter: 'all',
        auditStatusFilter: 'all', // all | diff | uncounted
        auditSearch: '',
        auditNote: '',
        auditMap: {}, // stockId -> { stockId, sku, name, boxNum, boxTotal, shelf, warehouse, bookCount, countedCount, isCounted }

        // Zaloga
        invQuery: '',
        invWhFilter: 'all',
        invLowOnly: false,

        // Premiki
        logsQuery: '',
        logsType: 'all',
    };

    const appRoot = document.getElementById('appRoot');
    const toastHost = document.getElementById('toastHost');

    function esc(v) {
        return String(v ?? '')
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function fmtDateTime(iso) {
        if (!iso) return '—';
        try {
            const d = new Date(iso);
            if (isNaN(d.getTime())) return String(iso).slice(0, 16);
            return d.toLocaleString('sl-SI', {
                day: '2-digit', month: '2-digit', year: 'numeric',
                hour: '2-digit', minute: '2-digit',
            });
        } catch {
            return String(iso).slice(0, 16);
        }
    }

    function showToast(msg, kind = 'ok') {
        const el = document.createElement('div');
        el.className = `toast ${kind === 'err' ? 'err' : 'ok'}`;
        el.textContent = msg;
        toastHost.appendChild(el);
        setTimeout(() => el.remove(), 4200);
    }

    async function api(action, opts = {}) {
        const method = (opts.method || 'GET').toUpperCase();
        const headers = { 'Accept': 'application/json' };
        let url = `api.php?action=${encodeURIComponent(action)}`;
        if (opts.params) {
            for (const [k, v] of Object.entries(opts.params)) {
                url += `&${encodeURIComponent(k)}=${encodeURIComponent(v)}`;
            }
        }
        const fetchOpts = {
            method,
            credentials: 'same-origin',
            headers,
        };
        if (method !== 'GET') {
            headers['Content-Type'] = 'application/json';
            if (state.csrfToken) {
                headers['X-CSRF-Token'] = state.csrfToken;
            }
            fetchOpts.body = JSON.stringify(opts.body || {});
        }
        const res = await fetch(url, fetchOpts);
        let data = {};
        try {
            data = await res.json();
        } catch {
            throw new Error(`Neveljaven odziv strežnika (${res.status})`);
        }
        if (res.status === 401 && state.user && action !== 'login') {
            state.user = null;
            state.csrfToken = '';
            render();
            throw new Error(data.error || 'Seja je potekla. Ponovno se prijavi.');
        }
        if (!res.ok || data.ok === false) {
            throw new Error(data.error || `Napaka ${res.status}`);
        }
        return data;
    }

    function warehouseLabel(id) {
        const found = state.warehouses.find((w) => w.id === id);
        if (found) return found.name;
        if (id === 'trgovina') return 'Prodajalna (Police)';
        if (id === 'spodnje') return 'Spodnje skladišče';
        if (id === 'zgornje') return 'Zgornje skladišče';
        return id || 'Skladišče';
    }

    function buildAuditRowsFromInventory() {
        const nextMap = {};
        for (const item of state.items) {
            for (const b of (item.breakdown || [])) {
                for (const loc of (b.locations || [])) {
                    const key = loc.stockId || `${item.sku}_b${b.boxNum}_${loc.name}`;
                    const prev = state.auditMap[key];
                    if (prev && prev.isCounted) {
                        nextMap[key] = {
                            ...prev,
                            name: item.name,
                            boxTotal: item.boxTotal,
                            bookCount: loc.count,
                        };
                    } else {
                        nextMap[key] = {
                            stockId: key,
                            sku: item.sku,
                            name: item.name,
                            boxNum: b.boxNum,
                            boxTotal: item.boxTotal,
                            shelf: loc.name,
                            warehouse: loc.warehouse,
                            bookCount: loc.count,
                            countedCount: loc.count,
                            isCounted: false,
                        };
                    }
                }
            }
        }
        state.auditMap = nextMap;
    }

    async function loadInventory() {
        const data = await api('inventory');
        state.items = data.items || [];
        state.warehouses = data.warehouses || [];
        if (data.syncMeta) state.syncMeta = data.syncMeta;
        buildAuditRowsFromInventory();
    }

    async function loadLogs() {
        const data = await api('logs', {
            params: {
                q: state.logsQuery,
                type: state.logsType,
                limit: 200,
            },
        });
        state.logs = data.logs || [];
        if (data.syncMeta) state.syncMeta = data.syncMeta;
    }

    async function loadAdminUsers() {
        if (!state.user || state.user.role !== 'admin') return;
        const data = await api('admin_users');
        state.adminUsers = data.users || [];
        state.adminTokens = data.tokens || [];
    }

    async function bootstrap() {
        state.loading = true;
        render();
        try {
            const h = await api('health');
            state.needsSetup = !!h.needsSetup;
            if (!state.needsSetup) {
                try {
                    const me = await api('me');
                    state.user = me.user;
                    state.csrfToken = me.csrfToken || '';
                    state.syncMeta = me.syncMeta || null;
                    await loadInventory();
                } catch {
                    state.user = null;
                }
            }
        } catch (err) {
            showToast(err.message || 'Napaka povezave s strežnikom.', 'err');
        } finally {
            state.loading = false;
            render();
        }
    }

    // --- RENDER: SETUP & LOGIN ---
    function renderSetupView() {
        appRoot.innerHTML = `
            <div class="auth-wrap">
                <form class="auth-card" id="setupForm">
                    <div class="auth-head">
                        <div class="brand-badge">S</div>
                        <div>
                            <h1>Prva nastavitev skrbnika</h1>
                            <p class="auth-sub">Strežnik še nima uporabnikov. Ustvari glavni skrbniški račun.</p>
                        </div>
                    </div>
                    <div id="authErr"></div>
                    <div class="field">
                        <label for="suUser">Uporabniško ime skrbnika</label>
                        <input id="suUser" type="text" required minlength="3" maxlength="32" autocomplete="username" placeholder="npr. admin">
                    </div>
                    <div class="field">
                        <label for="suDisplay">Ime in priimek (opcijsko)</label>
                        <input id="suDisplay" type="text" maxlength="100" placeholder="Vodja skladišča">
                    </div>
                    <div class="field">
                        <label for="suPass">Geslo (vsaj 8 znakov)</label>
                        <input id="suPass" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <div class="field">
                        <label for="suPass2">Ponovi geslo</label>
                        <input id="suPass2" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <button class="btn btn-primary" style="width:100%;" type="submit">Ustvari skrbnika in vstopi</button>
                </form>
            </div>
        `;
        const form = document.getElementById('setupForm');
        form.addEventListener('submit', async (e) => {
            e.preventDefault();
            const errBox = document.getElementById('authErr');
            const username = document.getElementById('suUser').value.trim();
            const displayName = document.getElementById('suDisplay').value.trim();
            const password = document.getElementById('suPass').value;
            const pass2 = document.getElementById('suPass2').value;
            if (password !== pass2) {
                errBox.innerHTML = `<div class="error-box">Gesli se ne ujemata.</div>`;
                return;
            }
            try {
                const res = await api('setup', {
                    method: 'POST',
                    body: { username, displayName, password },
                });
                state.needsSetup = false;
                state.user = res.user;
                state.csrfToken = res.csrfToken || '';
                state.syncMeta = res.syncMeta || null;
                await loadInventory();
                showToast('Skrbniški račun ustvarjen.');
                render();
            } catch (err) {
                errBox.innerHTML = `<div class="error-box">${esc(err.message)}</div>`;
            }
        });
    }

    function renderLoginView() {
        appRoot.innerHTML = `
            <div class="auth-wrap">
                <form class="auth-card" id="loginForm">
                    <div class="auth-head">
                        <div class="brand-badge">S</div>
                        <div>
                            <h1>Skladišče – Spletna prijava</h1>
                            <p class="auth-sub">Zaščiten dostop za izdajo blaga in inventuro</p>
                        </div>
                    </div>
                    <div id="authErr"></div>
                    <div class="field">
                        <label for="liUser">Uporabniško ime</label>
                        <input id="liUser" type="text" required autocomplete="username" autofocus>
                    </div>
                    <div class="field">
                        <label for="liPass">Geslo</label>
                        <input id="liPass" type="password" required autocomplete="current-password">
                    </div>
                    <button class="btn btn-primary" style="width:100%;" type="submit">Prijava</button>
                </form>
            </div>
        `;
        document.getElementById('loginForm').addEventListener('submit', async (e) => {
            e.preventDefault();
            const errBox = document.getElementById('authErr');
            const username = document.getElementById('liUser').value.trim();
            const password = document.getElementById('liPass').value;
            try {
                const res = await api('login', {
                    method: 'POST',
                    body: { username, password, mode: 'session' },
                });
                state.user = res.user;
                state.csrfToken = res.csrfToken || '';
                state.syncMeta = res.syncMeta || null;
                await loadInventory();
                showToast(`Dobrodošel, ${res.user.displayName}!`);
                render();
            } catch (err) {
                errBox.innerHTML = `<div class="error-box">${esc(err.message)}</div>`;
            }
        });
    }

    // --- RENDER: TAB 1 - IZDAJA ---
    function collectLocationsForItem(item) {
        const locs = [];
        for (const b of (item.breakdown || [])) {
            for (const l of (b.locations || [])) {
                if (l.count > 0) {
                    locs.push({
                        stockId: l.stockId,
                        boxNum: b.boxNum,
                        shelf: l.name,
                        warehouse: l.warehouse,
                        count: l.count,
                    });
                }
            }
        }
        return locs;
    }

    function addToDispatchCart(sku, mode = 'complete_set', locObj = null) {
        const item = state.items.find((i) => i.sku === sku);
        if (!item) {
            showToast(`Artikla ${sku} ni v bazi.`, 'err');
            return;
        }
        const locs = collectLocationsForItem(item);
        if (mode === 'complete_set') {
            if (item.completeSets <= 0) {
                showToast(`Artikel ${item.name} nima popolnih kompletov na zalogi.`, 'err');
                return;
            }
            const uid = `${sku}__complete`;
            const existing = state.dispatchCart.find((c) => c.uid === uid);
            if (existing) {
                if (existing.qty < item.completeSets) {
                    existing.qty += 1;
                } else {
                    showToast(`Dosežena največja zaloga kompletov (${item.completeSets}).`, 'err');
                    return;
                }
            } else {
                state.dispatchCart.push({
                    uid,
                    sku: item.sku,
                    name: item.name,
                    boxTotal: item.boxTotal,
                    mode: 'complete_set',
                    stockId: '',
                    boxNum: 1,
                    shelf: 'Celoten komplet',
                    maxQty: item.completeSets,
                    qty: 1,
                    locations: locs,
                });
            }
        } else if (locObj) {
            const uid = `${sku}__loc__${locObj.stockId}`;
            const existing = state.dispatchCart.find((c) => c.uid === uid);
            if (existing) {
                if (existing.qty < locObj.count) {
                    existing.qty += 1;
                } else {
                    showToast(`Dosežena zaloga na lokaciji (${locObj.count}).`, 'err');
                    return;
                }
            } else {
                state.dispatchCart.push({
                    uid,
                    sku: item.sku,
                    name: item.name,
                    boxTotal: item.boxTotal,
                    mode: 'location',
                    stockId: locObj.stockId,
                    boxNum: locObj.boxNum,
                    shelf: locObj.shelf,
                    maxQty: locObj.count,
                    qty: 1,
                    locations: locs,
                });
            }
        }
        renderTabContent();
    }

    function renderIzdajaTab(container) {
        const q = state.dispatchQuery.trim().toLowerCase();
        const filtered = state.items.filter((it) => {
            if (!q) return true;
            return it.sku.toLowerCase().includes(q)
                || it.name.toLowerCase().includes(q)
                || (it.primaryShelf || '').toLowerCase().includes(q);
        }).slice(0, 60);

        const cartRowsHtml = state.dispatchCart.length === 0
            ? `<p class="muted">Košarica izdaje je prazna. Dodaj artikel iz seznama ali skeniraj šifro z čitalcem.</p>`
            : state.dispatchCart.map((c, idx) => `
                <div class="cart-item" data-cart-idx="${idx}">
                    <div class="row-gap" style="justify-content:space-between; margin-bottom:6px;">
                        <div>
                            <span class="sku-code">${esc(c.sku)}</span>
                            <strong>${esc(c.name)}</strong>
                        </div>
                        <button type="button" class="btn btn-danger btn-sm" data-act="cart-remove" data-idx="${idx}">Odstrani</button>
                    </div>
                    <div class="row-gap" style="justify-content:space-between;">
                        <span class="muted">
                            ${c.mode === 'complete_set'
                                ? `Način: Celoten komplet (${c.boxTotal} šk.) · na voljo ${c.maxQty}`
                                : `Lokacija: Šk. ${c.boxNum}/${c.boxTotal} · ${esc(c.shelf)} · na voljo ${c.maxQty}`}
                        </span>
                        <div class="qty-ctrl">
                            <button type="button" class="btn btn-sm" data-act="cart-dec" data-idx="${idx}">−</button>
                            <input type="number" min="1" max="${c.maxQty}" value="${c.qty}" data-act="cart-qty" data-idx="${idx}">
                            <button type="button" class="btn btn-sm" data-act="cart-inc" data-idx="${idx}">+</button>
                        </div>
                    </div>
                </div>
            `).join('');

        const lastReceiptHtml = state.lastDispatchReceipt ? `
            <div class="card" style="border-color: rgba(52, 211, 153, 0.45);">
                <div class="card-head">
                    <div>
                        <h3 class="card-title">Potrdilo zadnje izdaje</h3>
                        <div class="muted">${esc(state.lastDispatchReceipt.time)} · Pripravil: ${esc(state.lastDispatchReceipt.user)}${state.lastDispatchReceipt.receiptNo ? ' · Št.: ' + esc(state.lastDispatchReceipt.receiptNo) : ''}</div>
                    </div>
                    <button type="button" class="btn btn-sm no-print" id="btnPrintDispatch">Natisni</button>
                </div>
                <ul style="margin:0; padding-left:18px;">
                    ${state.lastDispatchReceipt.summary.map((s) => `<li>${esc(s)}</li>`).join('')}
                </ul>
            </div>
        ` : '';

        container.innerHTML = `
            <div class="grid-2">
                <div class="card no-print">
                    <div class="card-head">
                        <div>
                            <h2 class="card-title">Spletna izdaja blaga</h2>
                            <div class="muted">Išči po šifri (SKU), nazivu ali skeniraj črtno kodo + Enter</div>
                        </div>
                    </div>
                    <div class="field">
                        <input id="dispatchSearchInput" type="text" value="${esc(state.dispatchQuery)}" placeholder="Vpiši ali skeniraj SKU (Enter takoj doda v košarico)...">
                    </div>
                    <div class="table-wrap">
                        <table>
                            <thead>
                                <tr>
                                    <th>Šifra / Artikel</th>
                                    <th>Kompleti</th>
                                    <th>Lokacije škatel</th>
                                    <th>Dodaj</th>
                                </tr>
                            </thead>
                            <tbody>
                                ${filtered.length === 0
                                    ? `<tr><td colspan="4" class="muted">Ni najdenih artiklov.</td></tr>`
                                    : filtered.map((it) => {
                                        const locs = collectLocationsForItem(it);
                                        const locBadges = locs.length > 0
                                            ? locs.map((l) => `<button type="button" class="btn btn-sm" style="margin:2px;" data-act="add-loc" data-sku="${esc(it.sku)}" data-stock="${esc(l.stockId)}">Šk.${l.boxNum} ${esc(l.shelf)} (${l.count})</button>`).join('')
                                            : `<span class="muted">Brez zaloge</span>`;
                                        return `
                                            <tr>
                                                <td>
                                                    <div class="sku-code">${esc(it.sku)}</div>
                                                    <div><strong>${esc(it.name)}</strong></div>
                                                    <div class="muted">${esc(it.category)} · ${esc(it.boxInfo)}</div>
                                                </td>
                                                <td>
                                                    <span class="pill ${it.completeSets > 0 ? 'ok' : 'danger'}">${it.completeSets} kom</span>
                                                </td>
                                                <td>${locBadges}</td>
                                                <td>
                                                    <button type="button" class="btn btn-primary btn-sm" ${it.completeSets <= 0 ? 'disabled' : ''} data-act="add-complete" data-sku="${esc(it.sku)}">+ Komplet</button>
                                                </td>
                                            </tr>
                                        `;
                                    }).join('')}
                            </tbody>
                        </table>
                    </div>
                </div>

                <div>
                    <div class="card no-print">
                        <div class="card-head">
                            <h2 class="card-title">Košarica izdaje (${state.dispatchCart.length})</h2>
                            ${state.dispatchCart.length > 0 ? `<button type="button" class="btn btn-sm" id="btnClearCart">Počisti</button>` : ''}
                        </div>
                        ${cartRowsHtml}
                        <div class="field" style="margin-top:12px;">
                            <label for="dispReceiptInput">Številka računa / dobavnice (opcijsko)</label>
                            <input id="dispReceiptInput" type="text" value="${esc(state.dispatchReceiptNo)}" placeholder="npr. 0519-101-264866">
                        </div>
                        <div class="field">
                            <label for="dispNoteInput">Opomba izdaje</label>
                            <input id="dispNoteInput" type="text" value="${esc(state.dispatchNote)}" placeholder="npr. Prevzem stranke na rampi">
                        </div>
                        <button type="button" class="btn btn-success" id="btnSubmitDispatch" style="width:100%;" ${state.dispatchCart.length === 0 ? 'disabled' : ''}>
                            Potrdi spletno izdajo (-zaloga)
                        </button>
                    </div>
                    ${lastReceiptHtml}
                </div>
            </div>
        `;

        const sInput = document.getElementById('dispatchSearchInput');
        sInput.addEventListener('input', () => {
            state.dispatchQuery = sInput.value;
            renderTabContent();
            const again = document.getElementById('dispatchSearchInput');
            if (again) {
                again.focus();
                again.setSelectionRange(again.value.length, again.value.length);
            }
        });
        sInput.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                const term = sInput.value.trim();
                const exact = state.items.find((i) => i.sku === term);
                if (exact) {
                    addToDispatchCart(exact.sku, 'complete_set');
                    state.dispatchQuery = '';
                    renderTabContent();
                    const again = document.getElementById('dispatchSearchInput');
                    if (again) again.focus();
                } else {
                    showToast(`Šifra "${term}" ni bila najdena.`, 'err');
                }
            }
        });

        document.getElementById('dispReceiptInput')?.addEventListener('input', (e) => { state.dispatchReceiptNo = e.target.value; });
        document.getElementById('dispNoteInput')?.addEventListener('input', (e) => { state.dispatchNote = e.target.value; });
        document.getElementById('btnClearCart')?.addEventListener('click', () => {
            state.dispatchCart = [];
            renderTabContent();
        });
        document.getElementById('btnPrintDispatch')?.addEventListener('click', () => window.print());

        container.querySelectorAll('[data-act="add-complete"]').forEach((btn) => {
            btn.addEventListener('click', () => addToDispatchCart(btn.dataset.sku, 'complete_set'));
        });
        container.querySelectorAll('[data-act="add-loc"]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const it = state.items.find((i) => i.sku === btn.dataset.sku);
                if (!it) return;
                const loc = collectLocationsForItem(it).find((l) => l.stockId === btn.dataset.stock);
                if (loc) addToDispatchCart(it.sku, 'location', loc);
            });
        });
        container.querySelectorAll('[data-act="cart-remove"]').forEach((btn) => {
            btn.addEventListener('click', () => {
                state.dispatchCart.splice(Number(btn.dataset.idx), 1);
                renderTabContent();
            });
        });
        container.querySelectorAll('[data-act="cart-dec"]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const c = state.dispatchCart[Number(btn.dataset.idx)];
                if (c && c.qty > 1) { c.qty--; renderTabContent(); }
            });
        });
        container.querySelectorAll('[data-act="cart-inc"]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const c = state.dispatchCart[Number(btn.dataset.idx)];
                if (c && c.qty < c.maxQty) { c.qty++; renderTabContent(); }
            });
        });
        container.querySelectorAll('[data-act="cart-qty"]').forEach((inp) => {
            inp.addEventListener('change', () => {
                const c = state.dispatchCart[Number(inp.dataset.idx)];
                if (!c) return;
                const val = Math.max(1, Math.min(c.maxQty, parseInt(inp.value, 10) || 1));
                c.qty = val;
                renderTabContent();
            });
        });

        document.getElementById('btnSubmitDispatch')?.addEventListener('click', async () => {
            if (state.dispatchCart.length === 0) return;
            const btn = document.getElementById('btnSubmitDispatch');
            btn.disabled = true;
            try {
                const payload = {
                    receiptNo: state.dispatchReceiptNo.trim(),
                    note: state.dispatchNote.trim(),
                    items: state.dispatchCart.map((c) => ({
                        sku: c.sku,
                        qty: c.qty,
                        mode: c.mode,
                        stockId: c.stockId,
                        boxNum: c.boxNum,
                        shelf: c.shelf,
                    })),
                };
                const res = await api('dispatch', { method: 'POST', body: payload });
                state.items = res.items || state.items;
                if (res.syncMeta) state.syncMeta = res.syncMeta;
                buildAuditRowsFromInventory();
                state.lastDispatchReceipt = {
                    time: fmtDateTime(new Date().toISOString()),
                    user: state.user.displayName,
                    receiptNo: payload.receiptNo,
                    summary: res.summary || [],
                };
                state.dispatchCart = [];
                state.dispatchReceiptNo = '';
                state.dispatchNote = '';
                updateTopBarMeta();
                showToast(`Izdaja uspešna (${res.dispatchedCount} postavk).`);
                renderTabContent();
            } catch (err) {
                btn.disabled = false;
                showToast(err.message, 'err');
            }
        });
    }

    // --- RENDER: TAB 2 - INVENTURA ---
    function getFilteredAuditRows() {
        const all = Object.values(state.auditMap);
        const q = state.auditSearch.trim().toLowerCase();
        return all.filter((r) => {
            if (state.auditWhFilter !== 'all' && r.warehouse !== state.auditWhFilter) return false;
            if (state.auditShelfFilter !== 'all' && r.shelf !== state.auditShelfFilter) return false;
            if (state.auditStatusFilter === 'diff' && !(r.isCounted && r.countedCount !== r.bookCount)) return false;
            if (state.auditStatusFilter === 'uncounted' && r.isCounted) return false;
            if (q && !r.sku.toLowerCase().includes(q) && !r.name.toLowerCase().includes(q) && !r.shelf.toLowerCase().includes(q)) return false;
            return true;
        }).sort((a, b) => a.shelf.localeCompare(b.shelf) || a.name.localeCompare(b.name) || (a.boxNum - b.boxNum));
    }

    function updateAuditDiffCell(stockId) {
        const entry = state.auditMap[stockId];
        if (!entry) return;
        const row = document.querySelector(`tr[data-stock-id="${CSS.escape(stockId)}"]`);
        if (!row) return;
        const diffCell = row.querySelector('[data-role="audit-diff"]');
        const inp = row.querySelector('[data-act="audit-input"]');
        if (inp && Number(inp.value) !== entry.countedCount) {
            inp.value = String(entry.countedCount);
        }
        if (diffCell) {
            const diff = entry.countedCount - entry.bookCount;
            if (!entry.isCounted) {
                diffCell.innerHTML = `<span class="pill">Neprešteto</span>`;
            } else if (diff === 0) {
                diffCell.innerHTML = `<span class="pill ok">Usklajeno (0)</span>`;
            } else {
                const sign = diff > 0 ? `+${diff}` : String(diff);
                diffCell.innerHTML = `<span class="pill warn">Odstopanje (${sign})</span>`;
            }
        }
        // Osveži KPI števce
        const all = Object.values(state.auditMap);
        const counted = all.filter((r) => r.isCounted);
        const diffs = counted.filter((r) => r.countedCount !== r.bookCount);
        const kpiCounted = document.getElementById('kpiAuditCounted');
        const kpiDiffs = document.getElementById('kpiAuditDiffs');
        const btnApply = document.getElementById('btnApplyAudit');
        if (kpiCounted) kpiCounted.textContent = String(counted.length);
        if (kpiDiffs) kpiDiffs.textContent = String(diffs.length);
        if (btnApply) {
            btnApply.textContent = `Potrdi in uskladi zalogo (${diffs.length} sprememb)`;
            btnApply.disabled = diffs.length === 0;
        }
    }

    function exportAuditCsv(rows) {
        const lines = ['"SKU";"Artikel";"Škatla";"Regal";"Skladišče";"Knjižno";"Prešteto";"Razlika"'];
        for (const r of rows) {
            const diff = r.isCounted ? (r.countedCount - r.bookCount) : '';
            const cVal = r.isCounted ? r.countedCount : '';
            lines.push(`"${r.sku}";"${r.name.replace(/"/g, '""')}";"${r.boxNum}/${r.boxTotal}";"${r.shelf.replace(/"/g, '""')}";"${warehouseLabel(r.warehouse)}";${r.bookCount};${cVal};${diff}`);
        }
        const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `inventura-${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    function renderInventuraTab(container) {
        const allRows = Object.values(state.auditMap);
        const shelves = [...new Set(allRows.map((r) => r.shelf))].sort();
        const filtered = getFilteredAuditRows();
        const countedCnt = allRows.filter((r) => r.isCounted).length;
        const diffCnt = allRows.filter((r) => r.isCounted && r.countedCount !== r.bookCount).length;

        container.innerHTML = `
            <div class="kpi-grid">
                <div class="kpi-tile"><div class="kpi-val">${allRows.length}</div><div class="kpi-lbl">Vseh pozicij</div></div>
                <div class="kpi-tile"><div class="kpi-val" id="kpiAuditCounted" style="color:var(--primary);">${countedCnt}</div><div class="kpi-lbl">Prešteto</div></div>
                <div class="kpi-tile"><div class="kpi-val" id="kpiAuditDiffs" style="color:var(--warning);">${diffCnt}</div><div class="kpi-lbl">Odstopanja</div></div>
            </div>

            <div class="card no-print">
                <div class="card-head">
                    <div>
                        <h2 class="card-title">Spletna inventura po regalih</h2>
                        <div class="muted">Preštej fizično stanje in uskladi knjižno zalogo s strežnikom</div>
                    </div>
                    <div class="row-gap">
                        <button type="button" class="btn btn-sm" id="btnAuditCsv">Izvoz CSV</button>
                        <button type="button" class="btn btn-sm" id="btnAuditPrint">Natisni zapisnik</button>
                        <button type="button" class="btn btn-danger btn-sm" id="btnAuditReset">Ponastavi štetje</button>
                    </div>
                </div>

                <div class="row-gap" style="margin-bottom:10px;">
                    <div style="flex:1; min-width:180px;">
                        <select id="auditWhSelect">
                            <option value="all">Vsa skladišča</option>
                            ${state.warehouses.map((w) => `<option value="${esc(w.id)}" ${state.auditWhFilter === w.id ? 'selected' : ''}>${esc(w.name)}</option>`).join('')}
                        </select>
                    </div>
                    <div style="flex:1; min-width:180px;">
                        <select id="auditShelfSelect">
                            <option value="all">Vsi regali in police</option>
                            ${shelves.map((s) => `<option value="${esc(s)}" ${state.auditShelfFilter === s ? 'selected' : ''}>${esc(s)}</option>`).join('')}
                        </select>
                    </div>
                    <div style="flex:1.4; min-width:220px;">
                        <input id="auditScanInput" type="text" value="${esc(state.auditSearch)}" placeholder="Išči ali skeniraj SKU (+ Enter za +1)...">
                    </div>
                </div>

                <div class="chips">
                    <button type="button" class="chip ${state.auditStatusFilter === 'all' ? 'active' : ''}" data-audit-filter="all">Vse (${allRows.length})</button>
                    <button type="button" class="chip ${state.auditStatusFilter === 'diff' ? 'active' : ''}" data-audit-filter="diff">Samo odstopanja (${diffCnt})</button>
                    <button type="button" class="chip ${state.auditStatusFilter === 'uncounted' ? 'active' : ''}" data-audit-filter="uncounted">Neprešteto</button>
                </div>
            </div>

            <div class="card">
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>Šifra / Artikel</th>
                                <th>Regal / Škatla</th>
                                <th>Knjižno</th>
                                <th>Prešteto</th>
                                <th>Status</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${filtered.length === 0
                                ? `<tr><td colspan="5" class="muted">Ni pozicij za izbrane filtre.</td></tr>`
                                : filtered.map((r) => {
                                    const diff = r.countedCount - r.bookCount;
                                    const statusHtml = !r.isCounted
                                        ? `<span class="pill">Neprešteto</span>`
                                        : (diff === 0
                                            ? `<span class="pill ok">Usklajeno (0)</span>`
                                            : `<span class="pill warn">Odstopanje (${diff > 0 ? '+' + diff : diff})</span>`);
                                    return `
                                        <tr data-stock-id="${esc(r.stockId)}">
                                            <td>
                                                <div class="sku-code">${esc(r.sku)}</div>
                                                <div><strong>${esc(r.name)}</strong></div>
                                            </td>
                                            <td>
                                                <div><strong>${esc(r.shelf)}</strong></div>
                                                <div class="muted">Šk. ${r.boxNum}/${r.boxTotal} · ${esc(warehouseLabel(r.warehouse))}</div>
                                            </td>
                                            <td><strong>${r.bookCount}</strong></td>
                                            <td>
                                                <div class="qty-ctrl">
                                                    <button type="button" class="btn btn-sm no-print" data-act="audit-dec" data-id="${esc(r.stockId)}">−</button>
                                                    <input type="number" min="0" value="${r.countedCount}" data-act="audit-input" data-id="${esc(r.stockId)}">
                                                    <button type="button" class="btn btn-sm no-print" data-act="audit-inc" data-id="${esc(r.stockId)}">+</button>
                                                    <button type="button" class="btn btn-sm no-print" title="Označi kot usklajeno" data-act="audit-match" data-id="${esc(r.stockId)}">✓</button>
                                                </div>
                                            </td>
                                            <td data-role="audit-diff">${statusHtml}</td>
                                        </tr>
                                    `;
                                }).join('')}
                        </tbody>
                    </table>
                </div>

                <div class="row-gap no-print" style="margin-top:14px; justify-content:space-between;">
                    <input id="auditNoteInput" type="text" style="flex:1; min-width:220px;" value="${esc(state.auditNote)}" placeholder="Opomba inventure (npr. Redni popis december)">
                    <button type="button" class="btn btn-success" id="btnApplyAudit" ${diffCnt === 0 ? 'disabled' : ''}>
                        Potrdi in uskladi zalogo (${diffCnt} sprememb)
                    </button>
                </div>
            </div>
        `;

        document.getElementById('auditWhSelect').addEventListener('change', (e) => {
            state.auditWhFilter = e.target.value;
            renderTabContent();
        });
        document.getElementById('auditShelfSelect').addEventListener('change', (e) => {
            state.auditShelfFilter = e.target.value;
            renderTabContent();
        });
        container.querySelectorAll('[data-audit-filter]').forEach((chip) => {
            chip.addEventListener('click', () => {
                state.auditStatusFilter = chip.dataset.auditFilter;
                renderTabContent();
            });
        });

        const scanInp = document.getElementById('auditScanInput');
        scanInp.addEventListener('input', () => {
            state.auditSearch = scanInp.value;
            renderTabContent();
            const again = document.getElementById('auditScanInput');
            if (again) {
                again.focus();
                again.setSelectionRange(again.value.length, again.value.length);
            }
        });
        scanInp.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                const term = scanInp.value.trim();
                const match = getFilteredAuditRows().find((r) => r.sku === term)
                    || Object.values(state.auditMap).find((r) => r.sku === term);
                if (match) {
                    match.countedCount = (match.isCounted ? match.countedCount : 0) + 1;
                    match.isCounted = true;
                    state.auditSearch = '';
                    showToast(`+1 na ${match.sku} (${match.shelf}): zdaj ${match.countedCount}`);
                    renderTabContent();
                    document.getElementById('auditScanInput')?.focus();
                } else {
                    showToast(`Šifra "${term}" ni bila najdena v inventuri.`, 'err');
                }
            }
        });

        container.querySelectorAll('[data-act="audit-dec"]').forEach((b) => {
            b.addEventListener('click', () => {
                const entry = state.auditMap[b.dataset.id];
                if (!entry) return;
                entry.countedCount = Math.max(0, (entry.isCounted ? entry.countedCount : entry.bookCount) - 1);
                entry.isCounted = true;
                updateAuditDiffCell(entry.stockId);
            });
        });
        container.querySelectorAll('[data-act="audit-inc"]').forEach((b) => {
            b.addEventListener('click', () => {
                const entry = state.auditMap[b.dataset.id];
                if (!entry) return;
                entry.countedCount = (entry.isCounted ? entry.countedCount : entry.bookCount) + 1;
                entry.isCounted = true;
                updateAuditDiffCell(entry.stockId);
            });
        });
        container.querySelectorAll('[data-act="audit-match"]').forEach((b) => {
            b.addEventListener('click', () => {
                const entry = state.auditMap[b.dataset.id];
                if (!entry) return;
                entry.countedCount = entry.bookCount;
                entry.isCounted = true;
                updateAuditDiffCell(entry.stockId);
            });
        });
        container.querySelectorAll('[data-act="audit-input"]').forEach((inp) => {
            inp.addEventListener('input', () => {
                const entry = state.auditMap[inp.dataset.id];
                if (!entry) return;
                entry.countedCount = Math.max(0, parseInt(inp.value, 10) || 0);
                entry.isCounted = true;
                updateAuditDiffCell(entry.stockId);
            });
        });

        document.getElementById('auditNoteInput')?.addEventListener('input', (e) => { state.auditNote = e.target.value; });
        document.getElementById('btnAuditPrint')?.addEventListener('click', () => window.print());
        document.getElementById('btnAuditCsv')?.addEventListener('click', () => exportAuditCsv(filtered));
        document.getElementById('btnAuditReset')?.addEventListener('click', () => {
            state.auditMap = {};
            buildAuditRowsFromInventory();
            renderTabContent();
        });

        document.getElementById('btnApplyAudit')?.addEventListener('click', async () => {
            const changed = Object.values(state.auditMap).filter((r) => r.isCounted && r.countedCount !== r.bookCount);
            if (changed.length === 0) return;
            const btn = document.getElementById('btnApplyAudit');
            btn.disabled = true;
            try {
                const res = await api('audit_apply', {
                    method: 'POST',
                    body: {
                        shelfFilter: state.auditShelfFilter,
                        note: state.auditNote.trim(),
                        entries: changed.map((r) => ({
                            stockId: r.stockId,
                            sku: r.sku,
                            boxNum: r.boxNum,
                            shelf: r.shelf,
                            warehouse: r.warehouse,
                            countedCount: r.countedCount,
                        })),
                    },
                });
                state.items = res.items || state.items;
                if (res.syncMeta) state.syncMeta = res.syncMeta;
                state.auditMap = {};
                buildAuditRowsFromInventory();
                state.auditNote = '';
                updateTopBarMeta();
                showToast(`Inventura shranjena (${res.adjustedCount} usklajenih pozicij).`);
                renderTabContent();
            } catch (err) {
                btn.disabled = false;
                showToast(err.message, 'err');
            }
        });
    }

    // --- RENDER: TAB 3 - ZALOGA ---
    function exportInventoryCsv(rows) {
        const lines = ['"SKU";"Naziv";"Kategorija";"Škatle";"Popolni kompleti";"Glavni regal";"Prodajalna";"Zgornje";"Spodnje"'];
        for (const it of rows) {
            lines.push(`"${it.sku}";"${it.name.replace(/"/g, '""')}";"${it.category}";${it.boxTotal};${it.completeSets};"${it.primaryShelf.replace(/"/g, '""')}";${it.storeQuantity};${it.zgornjeQuantity};${it.spodnjeQuantity}`);
        }
        const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `zaloga-skladisce-${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    function renderZalogaTab(container) {
        const q = state.invQuery.trim().toLowerCase();
        const filtered = state.items.filter((it) => {
            if (state.invLowOnly && !it.isLowStock) return false;
            if (state.invWhFilter !== 'all') {
                const hasInWh = (it.breakdown || []).some((b) => (b.locations || []).some((l) => l.warehouse === state.invWhFilter && l.count > 0));
                if (!hasInWh) return false;
            }
            if (q && !it.sku.toLowerCase().includes(q) && !it.name.toLowerCase().includes(q) && !(it.primaryShelf || '').toLowerCase().includes(q)) return false;
            return true;
        });

        const totalUnits = state.items.reduce((acc, i) => acc + (i.completeSets || 0), 0);
        const lowCount = state.items.filter((i) => i.isLowStock).length;

        container.innerHTML = `
            <div class="kpi-grid">
                <div class="kpi-tile"><div class="kpi-val">${state.items.length}</div><div class="kpi-lbl">Artiklov</div></div>
                <div class="kpi-tile"><div class="kpi-val" style="color:var(--success);">${totalUnits}</div><div class="kpi-lbl">Skupaj kompletov</div></div>
                <div class="kpi-tile"><div class="kpi-val" style="color:var(--danger);">${lowCount}</div><div class="kpi-lbl">Nizka zaloga</div></div>
            </div>
            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Pregled zaloge po lokacijah</h2>
                    <button type="button" class="btn btn-sm" id="btnInvCsv">Izvoz CSV (Excel)</button>
                </div>
                <div class="field">
                    <input id="invSearchInput" type="text" value="${esc(state.invQuery)}" placeholder="Išči šifro (SKU), naziv ali regal...">
                </div>
                <div class="chips">
                    <button type="button" class="chip ${!state.invLowOnly && state.invWhFilter === 'all' ? 'active' : ''}" data-inv-wh="all">Vse lokacije</button>
                    <button type="button" class="chip ${state.invLowOnly ? 'active' : ''}" id="btnInvLow">Nizka zaloga (${lowCount})</button>
                    ${state.warehouses.map((w) => `<button type="button" class="chip ${state.invWhFilter === w.id ? 'active' : ''}" data-inv-wh="${esc(w.id)}">${esc(w.name)}</button>`).join('')}
                </div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>Šifra / Artikel</th>
                                <th>Kompleti</th>
                                <th>Razčlenitev po škatlah in policah</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${filtered.length === 0
                                ? `<tr><td colspan="3" class="muted">Ni artiklov za prikaz.</td></tr>`
                                : filtered.map((it) => `
                                    <tr>
                                        <td>
                                            <div class="sku-code">${esc(it.sku)}</div>
                                            <div><strong>${esc(it.name)}</strong></div>
                                            <div class="muted">${esc(it.category)} · Glavni regal: ${esc(it.primaryShelf)}</div>
                                        </td>
                                        <td>
                                            <span class="pill ${it.completeSets > 0 ? 'ok' : 'danger'}">${it.completeSets} ${esc(it.unit)}</span>
                                            ${it.hasIncomplete ? `<div class="muted" style="color:var(--warning); margin-top:4px;">Nepopolno: ${esc(it.missingSummary)}</div>` : ''}
                                        </td>
                                        <td>
                                            ${(it.breakdown || []).map((b) => `
                                                <div class="muted" style="margin-bottom:2px;">
                                                    <strong>Šk.${b.boxNum}/${b.boxTotal}:</strong> ${b.count} kos (${esc(b.location)})
                                                </div>
                                            `).join('')}
                                        </td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>
        `;

        const inp = document.getElementById('invSearchInput');
        inp.addEventListener('input', () => {
            state.invQuery = inp.value;
            renderTabContent();
            const again = document.getElementById('invSearchInput');
            if (again) {
                again.focus();
                again.setSelectionRange(again.value.length, again.value.length);
            }
        });
        container.querySelectorAll('[data-inv-wh]').forEach((ch) => {
            ch.addEventListener('click', () => {
                state.invWhFilter = ch.dataset.invWh;
                state.invLowOnly = false;
                renderTabContent();
            });
        });
        document.getElementById('btnInvLow')?.addEventListener('click', () => {
            state.invLowOnly = !state.invLowOnly;
            renderTabContent();
        });
        document.getElementById('btnInvCsv')?.addEventListener('click', () => exportInventoryCsv(filtered));
    }

    // --- RENDER: TAB 4 - PREMIKI ---
    function renderPremikiTab(container) {
        container.innerHTML = `
            <div class="card">
                <div class="card-head">
                    <div>
                        <h2 class="card-title">Dnevnik premikov in revizijska sled</h2>
                        <div class="muted">Prikaz mobilnih (DEV-...) in spletnih (WEB:...) sprememb</div>
                    </div>
                    <button type="button" class="btn btn-sm" id="btnReloadLogs">Osveži</button>
                </div>
                <div class="row-gap" style="margin-bottom:10px;">
                    <input id="logsSearchInput" type="text" style="flex:1; min-width:220px;" value="${esc(state.logsQuery)}" placeholder="Išči SKU, artikel, opombo, uporabnika...">
                    <select id="logsTypeSelect" style="width:200px;">
                        <option value="all" ${state.logsType === 'all' ? 'selected' : ''}>Vsi premiki</option>
                        <option value="out" ${state.logsType === 'out' ? 'selected' : ''}>Izdaje (out)</option>
                        <option value="in" ${state.logsType === 'in' ? 'selected' : ''}>Prevzemi (in)</option>
                        <option value="adjust" ${state.logsType === 'adjust' ? 'selected' : ''}>Inventure (adjust)</option>
                        <option value="create" ${state.logsType === 'create' ? 'selected' : ''}>Novi vnosi (create)</option>
                    </select>
                </div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>Čas</th>
                                <th>Tip</th>
                                <th>Šifra / Artikel</th>
                                <th>Sprememba</th>
                                <th>Opomba</th>
                                <th>Vir / Uporabnik</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${state.logs.length === 0
                                ? `<tr><td colspan="6" class="muted">Ni zabeleženih premikov.</td></tr>`
                                : state.logs.map((l) => {
                                    const delta = Number(l.changeAmount || 0);
                                    const sign = delta > 0 ? `+${delta}` : String(delta);
                                    const kindClass = l.changeType === 'out' ? 'danger' : (l.changeType === 'adjust' ? 'warn' : 'ok');
                                    return `
                                        <tr>
                                            <td class="muted">${esc(fmtDateTime(l.timestamp))}</td>
                                            <td><span class="pill ${kindClass}">${esc(l.changeType)}</span></td>
                                            <td>
                                                <div class="sku-code">${esc(l.sku)}</div>
                                                <div>${esc(l.itemName)}</div>
                                            </td>
                                            <td><strong>${esc(sign)}</strong> → ${l.resultingQty}</td>
                                            <td>${esc(l.note)}${l.shelf ? ` <span class="muted">(${esc(l.shelf)})</span>` : ''}</td>
                                            <td class="muted">${esc(l.userName || l.deviceId || '—')}</td>
                                        </tr>
                                    `;
                                }).join('')}
                        </tbody>
                    </table>
                </div>
            </div>
        `;

        document.getElementById('btnReloadLogs')?.addEventListener('click', async () => {
            await loadLogs();
            renderTabContent();
        });
        document.getElementById('logsTypeSelect')?.addEventListener('change', async (e) => {
            state.logsType = e.target.value;
            await loadLogs();
            renderTabContent();
        });
        const lInp = document.getElementById('logsSearchInput');
        lInp?.addEventListener('keydown', async (e) => {
            if (e.key === 'Enter') {
                state.logsQuery = lInp.value;
                await loadLogs();
                renderTabContent();
            }
        });
    }

    // --- RENDER: TAB 5 - UPORABNIKI & SINHRO ---
    function renderUporabnikiTab(container) {
        const isAdmin = state.user?.role === 'admin';
        const adminHtml = isAdmin ? `
            <div class="grid-2">
                <div class="card">
                    <h2 class="card-title" style="margin-bottom:12px;">Dodaj novega uporabnika</h2>
                    <form id="createUserForm">
                        <div class="field">
                            <label for="cuUser">Uporabniško ime</label>
                            <input id="cuUser" type="text" required minlength="3" maxlength="32" placeholder="npr. janja">
                        </div>
                        <div class="field">
                            <label for="cuDisplay">Ime in priimek</label>
                            <input id="cuDisplay" type="text" placeholder="Janja Novak">
                        </div>
                        <div class="field">
                            <label for="cuRole">Vloga</label>
                            <select id="cuRole">
                                <option value="staff">Osebje / Skladiščnik (Izdaja, Inventura, Sync)</option>
                                <option value="admin">Skrbnik (Polni dostop)</option>
                            </select>
                        </div>
                        <div class="field">
                            <label for="cuPass">Začetno geslo (vsaj 8 znakov)</label>
                            <input id="cuPass" type="password" required minlength="8">
                        </div>
                        <button class="btn btn-primary" type="submit">Ustvari uporabnika</button>
                    </form>
                </div>

                <div class="card">
                    <h2 class="card-title" style="margin-bottom:8px;">Varnostna kopija podatkov (JSON)</h2>
                    <p class="muted" style="margin-top:0;">Prenesi celotno bazo strežnika v JSON ali uvozi obstoječi backup iz Android APK-ja.</p>
                    <div class="row-gap" style="margin-bottom:12px;">
                        <a class="btn btn-primary" href="api.php?action=backup_download&download=1">Prenesi Backup JSON</a>
                    </div>
                    <div class="field">
                        <label for="backupUploadInput">Uvozi Backup JSON v strežnik</label>
                        <input id="backupUploadInput" type="file" accept=".json,.skladisce,application/json">
                    </div>
                    <button type="button" class="btn" id="btnImportBackup">Uvozi izbrano datoteko</button>
                </div>
            </div>

            <div class="card">
                <h2 class="card-title" style="margin-bottom:10px;">Uporabniki (${state.adminUsers.length})</h2>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>Uporabnik</th>
                                <th>Vloga</th>
                                <th>Status</th>
                                <th>Zadnja prijava</th>
                                <th>Dejanja</th>
                            </tr>
                        </thead>
                        <tbody>
                            ${state.adminUsers.map((u) => `
                                <tr>
                                    <td><strong>${esc(u.displayName)}</strong> <span class="muted">(${esc(u.username)})</span></td>
                                    <td><span class="pill ${u.role === 'admin' ? 'info' : ''}">${esc(u.role)}</span></td>
                                    <td><span class="pill ${u.isActive ? 'ok' : 'danger'}">${u.isActive ? 'Aktiven' : 'Onemogočen'}</span></td>
                                    <td class="muted">${esc(fmtDateTime(u.lastLoginAt))}</td>
                                    <td>
                                        <div class="row-gap">
                                            ${u.id !== state.user.id ? `
                                                <button type="button" class="btn btn-sm" data-act="toggle-user" data-id="${u.id}" data-active="${u.isActive ? '0' : '1'}">
                                                    ${u.isActive ? 'Onemogoči' : 'Omogoči'}
                                                </button>
                                            ` : `<span class="muted">Trenutna seja</span>`}
                                            <button type="button" class="btn btn-sm" data-act="reset-pw" data-id="${u.id}" data-name="${esc(u.username)}">Ponastavi geslo</button>
                                        </div>
                                    </td>
                                </tr>
                            `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>

            <div class="card">
                <h2 class="card-title" style="margin-bottom:10px;">Povezane Android naprave (API žetoni)</h2>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>Naprava</th>
                                <th>Uporabnik</th>
                                <th>Zadnja uporaba</th>
                                <th>Velja do</th>
                                <th>Stanje</th>
                                <th></th>
                            </tr>
                        </thead>
                        <tbody>
                            ${state.adminTokens.length === 0
                                ? `<tr><td colspan="6" class="muted">Ni izdanih žetonov naprav.</td></tr>`
                                : state.adminTokens.map((t) => `
                                    <tr>
                                        <td><strong>${esc(t.deviceName || 'Android')}</strong> <span class="muted">(${esc(t.deviceId)})</span></td>
                                        <td>${esc(t.username)}</td>
                                        <td class="muted">${esc(fmtDateTime(t.lastUsedAt))}</td>
                                        <td class="muted">${esc(fmtDateTime(t.expiresAt))}</td>
                                        <td><span class="pill ${t.revoked ? 'danger' : 'ok'}">${t.revoked ? 'Preklican' : 'Aktiven'}</span></td>
                                        <td>
                                            ${!t.revoked ? `<button type="button" class="btn btn-danger btn-sm" data-act="revoke-tok" data-id="${t.id}">Prekliči dostop</button>` : ''}
                                        </td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>
        ` : '';

        container.innerHTML = `
            <div class="card">
                <h2 class="card-title" style="margin-bottom:10px;">Moj račun (${esc(state.user.displayName)} · ${esc(state.user.role)})</h2>
                <form id="selfPwForm" class="row-gap" style="align-items:flex-end;">
                    <div class="field" style="flex:1; min-width:180px; margin-bottom:0;">
                        <label for="spCur">Trenutno geslo</label>
                        <input id="spCur" type="password" required>
                    </div>
                    <div class="field" style="flex:1; min-width:180px; margin-bottom:0;">
                        <label for="spNew">Novo geslo (vsaj 8 znakov)</label>
                        <input id="spNew" type="password" required minlength="8">
                    </div>
                    <button type="submit" class="btn btn-primary">Spremeni geslo</button>
                </form>
            </div>
            ${adminHtml}
        `;

        document.getElementById('selfPwForm').addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('change_password', {
                    method: 'POST',
                    body: {
                        currentPassword: document.getElementById('spCur').value,
                        newPassword: document.getElementById('spNew').value,
                    },
                });
                e.target.reset();
                showToast('Geslo uspešno posodobljeno.');
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        if (!isAdmin) return;

        document.getElementById('createUserForm')?.addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('admin_create_user', {
                    method: 'POST',
                    body: {
                        username: document.getElementById('cuUser').value.trim(),
                        displayName: document.getElementById('cuDisplay').value.trim(),
                        role: document.getElementById('cuRole').value,
                        password: document.getElementById('cuPass').value,
                    },
                });
                e.target.reset();
                await loadAdminUsers();
                showToast('Uporabnik ustvarjen.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        container.querySelectorAll('[data-act="toggle-user"]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                try {
                    await api('admin_update_user', {
                        method: 'POST',
                        body: {
                            userId: Number(btn.dataset.id),
                            isActive: btn.dataset.active === '1',
                        },
                    });
                    await loadAdminUsers();
                    showToast('Status uporabnika posodobljen.');
                    renderTabContent();
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });

        container.querySelectorAll('[data-act="reset-pw"]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                const pw = window.prompt(`Novo geslo (vsaj 8 znakov) za ${btn.dataset.name}:`);
                if (!pw) return;
                try {
                    await api('admin_update_user', {
                        method: 'POST',
                        body: { userId: Number(btn.dataset.id), newPassword: pw },
                    });
                    showToast(`Geslo za ${btn.dataset.name} ponastavljeno.`);
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });

        container.querySelectorAll('[data-act="revoke-tok"]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                try {
                    await api('admin_revoke_token', {
                        method: 'POST',
                        body: { tokenId: Number(btn.dataset.id) },
                    });
                    await loadAdminUsers();
                    showToast('Dostop napravi preklican.');
                    renderTabContent();
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });

        document.getElementById('btnImportBackup')?.addEventListener('click', async () => {
            const fileInp = document.getElementById('backupUploadInput');
            const f = fileInp?.files?.[0];
            if (!f) {
                showToast('Najprej izberi .json datoteko.', 'err');
                return;
            }
            try {
                const txt = await f.text();
                const parsed = JSON.parse(txt);
                const res = await api('admin_import_backup', { method: 'POST', body: parsed });
                await loadInventory();
                updateTopBarMeta();
                showToast(`Uvoz uspel (+${res.mergeStats.addedArticles} artiklov, ${res.mergeStats.updatedRecords} zapisov).`);
            } catch (err) {
                showToast(err.message || 'Neveljaven JSON.', 'err');
            }
        });
    }

    function updateTopBarMeta() {
        const el = document.getElementById('topHashPill');
        if (el && state.syncMeta) {
            el.textContent = `Strežnik v${state.syncMeta.dbVersion} · ${state.syncMeta.hashHex}`;
        }
    }

    function renderTabContent() {
        const container = document.getElementById('tabContent');
        if (!container) return;
        if (state.activeTab === 'izdaja') renderIzdajaTab(container);
        else if (state.activeTab === 'inventura') renderInventuraTab(container);
        else if (state.activeTab === 'zaloga') renderZalogaTab(container);
        else if (state.activeTab === 'premiki') renderPremikiTab(container);
        else if (state.activeTab === 'uporabniki') renderUporabnikiTab(container);
    }

    function renderMainShell() {
        const metaTxt = state.syncMeta ? `Strežnik v${state.syncMeta.dbVersion} · ${state.syncMeta.hashHex}` : 'Povezan';
        const tabs = [
            ['izdaja', 'Izdaja'],
            ['inventura', 'Inventura'],
            ['zaloga', 'Zaloga'],
            ['premiki', 'Premiki'],
            ['uporabniki', 'Uporabniki & Sinhro'],
        ];

        appRoot.innerHTML = `
            <header class="topbar">
                <div class="topbar-inner">
                    <div class="brand-row">
                        <div class="brand-badge">S</div>
                        <div>
                            <div class="brand-title">Skladišče Web Portal</div>
                            <div class="brand-meta">Prijavljen: ${esc(state.user.displayName)} (${esc(state.user.role)})</div>
                        </div>
                    </div>
                    <div class="topbar-actions">
                        <span id="topHashPill" class="pill info">${esc(metaTxt)}</span>
                        <button type="button" class="btn btn-sm" id="btnRefreshAll">Osveži stanje</button>
                        <button type="button" class="btn btn-danger btn-sm" id="btnLogout">Odjava</button>
                    </div>
                </div>
                <nav class="nav-tabs" aria-label="Glavna navigacija">
                    ${tabs.map(([id, lbl]) => `
                        <button type="button" class="tab-btn ${state.activeTab === id ? 'active' : ''}" data-tab="${id}">${lbl}</button>
                    `).join('')}
                </nav>
            </header>
            <main class="main-container">
                <div id="tabContent"></div>
            </main>
        `;

        document.getElementById('btnRefreshAll').addEventListener('click', async () => {
            try {
                await loadInventory();
                if (state.activeTab === 'premiki') await loadLogs();
                if (state.activeTab === 'uporabniki') await loadAdminUsers();
                updateTopBarMeta();
                renderTabContent();
                showToast('Stanje osveženo.');
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('btnLogout').addEventListener('click', async () => {
            try {
                await api('logout', { method: 'POST' });
            } catch { /* ignore */ }
            state.user = null;
            state.csrfToken = '';
            render();
        });

        appRoot.querySelectorAll('[data-tab]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                state.activeTab = btn.dataset.tab;
                appRoot.querySelectorAll('[data-tab]').forEach((b) => b.classList.toggle('active', b.dataset.tab === state.activeTab));
                if (state.activeTab === 'premiki') await loadLogs().catch((e) => showToast(e.message, 'err'));
                if (state.activeTab === 'uporabniki') await loadAdminUsers().catch((e) => showToast(e.message, 'err'));
                renderTabContent();
            });
        });

        renderTabContent();
    }

    function render() {
        if (state.loading) return;
        if (state.needsSetup) {
            renderSetupView();
        } else if (!state.user) {
            renderLoginView();
        } else {
            renderMainShell();
        }
    }

    bootstrap();
})();
